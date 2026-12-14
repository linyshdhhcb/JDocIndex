package dev.docindex.app.jdbc;

import dev.docindex.api.InputSnapshot;
import dev.docindex.task.TaskStore.CollectionProfile;
import dev.docindex.task.TaskHashes;
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static dev.docindex.app.jdbc.JdbcJobs.*;
import static dev.docindex.app.internal.MigrationSql.*;

/** One scan per managed root and rule. Never prune before a complete second inventory. */
public final class JdbcScan implements ScanFiles.Session {
    private final JdbcJobs jobs;
    private final UUID id = UUID.randomUUID();
    private final String scope;
    private final FileChannel channel;
    private final boolean prune;

    JdbcScan(JdbcJobs jobs, CollectionProfile profile, Path managed, String root, String rule, boolean prune)
            throws IOException {
        this.jobs = jobs;
        this.prune = prune;
        scope = TaskHashes.hash(profile.id().toString(), root, rule);
        Files.createDirectories(managed);
        channel = lock(managed.resolve("scan-" + scope + ".lock"));
    }

    public static FileChannel lock(Path path) throws IOException {
        var channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            if (channel.tryLock() == null) throw new IOException("maintenance busy");
            return channel;
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw new IOException("maintenance lock unavailable", failure);
        }
    }

    @Override public void close() throws IOException { channel.close(); }

    public boolean ingest(String relative, InputSnapshot snapshot, String pipeline) throws SQLException {
        String key = "scan:" + TaskHashes.hash(scope, relative);
        long previous = jobs.tx(c -> {
            try (var s = sql(c, """
                    SELECT j.generation FROM jdi_job_v1 j JOIN jdi_head_v1 h
                      ON j.scope_id=h.scope_id AND j.src=h.src AND j.generation=h.generation
                    WHERE j.scope_id=? AND j.src=? AND j.input_hash=? AND j.pipeline=? AND j.input_name=?
                      AND j.stage IN ('READY','RUNNING','REVIEW_REQUIRED','PUBLISHED')
                    """, jobs.scope, key, snapshot.sha256(), pipeline, snapshot.originalFileName());
                 var r = s.executeQuery()) { return r.next() ? r.getLong(1) : 0L; }
        });
        long generation = previous;
        boolean created = false;
        if (previous == 0) {
            UUID proposed = UUID.randomUUID();
            var job = jobs.accept(key, id + ":" + key, snapshot, pipeline, proposed);
            created = proposed.equals(job);
            generation = JdbcCatalog.generation(jobs, job);
        }
        long revision = generation;
        jobs.tx(c -> {
            update(c, "DELETE FROM jdi_scan_v1 WHERE scan_scope=? AND src=?", scope, key);
            return update(c, "INSERT INTO jdi_scan_v1 VALUES(?,?,?,?)", scope, key, revision, id);
        });
        return created;
    }

    public TaskBackend.Scan complete(int size) throws SQLException {
        int removed = !prune ? 0 : jobs.tx(c -> {
            int count = 0;
            try (var s = sql(c, "SELECT src,generation FROM jdi_scan_v1 WHERE scan_scope=? AND scan_id<>? ORDER BY src",
                    scope, id); var rows = s.executeQuery()) {
                while (rows.next()) {
                    String key = rows.getString(1);
                    long generation = rows.getLong(2);
                    if (jobs.lockHead(c, key) != generation) continue;
                    var deletion = UUID.randomUUID();
                    update(c, """
                            INSERT INTO jdi_job_v1(id,scope_id,src,generation,request_id,stage)
                            VALUES(?,?,?,?,?,'DELETED')
                            """, deletion, jobs.scope, key, generation + 1, "prune-" + deletion);
                    jobs.delta(c, key, deletion);
                    jobs.retire(c, key);
                    update(c, "UPDATE jdi_head_v1 SET generation=generation+1,active_id=NULL WHERE scope_id=? AND src=?",
                            jobs.scope, key);
                    update(c, """
                            UPDATE jdi_job_v1 SET stage='SUPERSEDED',claim=NULL WHERE scope_id=? AND src=?
                            AND generation=? AND stage IN ('READY','RUNNING','FAILED','REVIEW_REQUIRED')
                            """, jobs.scope, key, generation);
                    count++;
                }
            }
            update(c, "DELETE FROM jdi_scan_v1 WHERE scan_scope=? AND scan_id<>?", scope, id);
            return count;
        });
        return new TaskBackend.Scan(id, size, removed);
    }

    private record Candidate(UUID id, String snapshot, String artifact) {}

    public static TaskBackend.Gc gc(JdbcJobs jobs, Path root, int days, boolean apply) throws SQLException, IOException {
        var candidates = jobs.tx(c -> {
            var list = new ArrayList<Candidate>();
            try (var s = sql(c, """
                    SELECT j.id,j.input_ref,j.artifact FROM jdi_job_v1 j JOIN jdi_head_v1 h
                    ON j.scope_id=h.scope_id AND j.src=h.src
                    WHERE j.scope_id=? AND (h.active_id IS NULL OR h.active_id<>j.id)
                    AND (j.stage='PURGING' OR (
                        (j.stage IN ('CANCELLED','SUPERSEDED','REJECTED') OR
                         (j.stage='PUBLISHED' AND j.generation<h.generation))
                        AND coalesce(j.retired_at,j.created_at)<=CURRENT_TIMESTAMP - (CAST(? AS INTEGER) * INTERVAL '1' DAY)))
                    """, jobs.scope, days); var rows = s.executeQuery()) {
                while (rows.next()) list.add(new Candidate(rows.getObject(1, UUID.class), rows.getString(2), rows.getString(3)));
            }
            return list;
        });
        if (!apply || candidates.isEmpty()) return new TaskBackend.Gc(apply, candidates.size(), 0, 0);
        int purged = 0;
        var managed = root.toRealPath();
        try (var guard = lock(managed.resolve("maintenance.lock"))) {
            for (var item : candidates) {
                if (jobs.tx(c -> update(c, """
                        UPDATE jdi_job_v1 SET stage='PURGING' WHERE id=? AND scope_id=?
                        AND stage IN ('PURGING','CANCELLED','SUPERSEDED','REJECTED','PUBLISHED')
                        AND NOT EXISTS (SELECT 1 FROM jdi_head_v1 WHERE active_id=?)
                        """, item.id, jobs.scope, item.id)) != 1) continue;
                ManagedFiles.remove(managed, item.snapshot, item.artifact);
                jobs.tx(c -> {
                    var hashes = new java.util.HashSet<String>();
                    try (var s = sql(c, "SELECT payload FROM jdi_entry_v1 WHERE job_id=? AND payload IS NOT NULL", item.id);
                         var rows = s.executeQuery()) {
                        while (rows.next()) hashes.add(rows.getString(1));
                    }
                    update(c, "DELETE FROM jdi_entry_v1 WHERE job_id=?", item.id);
                    for (String hash : hashes)
                        update(c, "DELETE FROM jdi_payload_v1 WHERE hash=? AND NOT EXISTS "
                                + "(SELECT 1 FROM jdi_entry_v1 WHERE payload=?)", hash, hash);
                    return update(c, """
                            UPDATE jdi_job_v1 SET stage='PURGED',input_ref=NULL,artifact=NULL
                            WHERE id=? AND stage='PURGING'
                            """, item.id);
                });
                purged++;
            }
        }
        return new TaskBackend.Gc(true, candidates.size(), purged, 0);
    }
}
