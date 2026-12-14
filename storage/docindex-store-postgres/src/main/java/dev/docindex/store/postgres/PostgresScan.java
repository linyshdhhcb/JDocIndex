package dev.docindex.store.postgres;

import dev.docindex.api.InputSnapshot;
import dev.docindex.store.postgres.PostgresCollections.CollectionProfile;
import dev.docindex.store.postgres.PostgresIngestRequests.IngestResult;
import dev.docindex.store.postgres.PostgresIngestRequests.Source;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;

import static dev.docindex.store.postgres.PostgresIndexWork.bind;
import static dev.docindex.store.postgres.PostgresIndexWork.update;

/** A scan owns one root at a time. No transaction spans filesystem traversal. */
public final class PostgresScan implements AutoCloseable {
    private final UUID id = UUID.randomUUID();
    private final CollectionProfile collection;
    private final String scope;
    private final Connection lease;
    private final PostgresIngestRequests requests;
    private final PostgresIndexWork work;
    private final boolean prune;
    private boolean finished;

    public PostgresScan(DataSource db, CollectionProfile collection, String root, String rule, boolean prune)
            throws SQLException {
        this.collection = collection;
        this.scope = PostgresHashes.hash(collection.id().toString(), root, rule);
        this.requests = new PostgresIngestRequests(db);
        this.work = new PostgresIndexWork(db);
        this.prune = prune;
        this.lease = db.getConnection();
        boolean acquired = false;
        try {
            if (!lease.getAutoCommit()) throw new SQLException("Scan lease requires autocommit");
            try (var query = lease.prepareStatement("SELECT pg_try_advisory_lock(hashtextextended(?, 1))")) {
                bind(query, scope);
                try (var row = query.executeQuery()) {
                    row.next();
                    if (!row.getBoolean(1)) throw new IllegalArgumentException("Scan already running for this root");
                }
            }
            acquired = true;
            try (var interrupted = lease.prepareStatement("""
                    UPDATE docindex.di_scan SET status='INCOMPLETE',finished_at=now(),error_code='INTERRUPTED'
                    WHERE scope=? AND status='RUNNING'
                    """)) {
                bind(interrupted, scope);
                interrupted.executeUpdate();
            }
            update(lease, """
                    INSERT INTO docindex.di_scan(id,collection_id,root_path,scope,key_rule,prune_missing)
                    VALUES (?,?,?,?,?,?)
                    """, id, collection.id(), root, scope, rule, prune);
        } catch (SQLException | RuntimeException failure) {
            try (lease) {
                if (acquired) unlock();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    public UUID id() { return id; }

    public String key(String relative) {
        return "scan:" + PostgresHashes.hash(scope, relative);
    }

    public boolean ingest(String relative, Path root, InputSnapshot snapshot, String pipeline) throws SQLException {
        String key = key(relative);
        return requests.accept(collection, key, id + ":" + key, root, snapshot, pipeline,
                new FileRecord(id, relative)).retainedInputSnapshot();
    }

    record FileRecord(UUID id, String relative) {
        void record(Connection connection, String key, IngestResult result, long revision) throws SQLException {
            update(connection, """
                    INSERT INTO docindex.di_scan_file(scan_id,relative_path,source_key,source_id,revision,job_id,result)
                    SELECT id,?,?,?,?,?,? FROM docindex.di_scan WHERE id=? AND status='RUNNING' FOR SHARE
                    """, relative, key, result.sourceId(), revision, result.jobId(), result.status(), id);
        }
    }

    public void fail(String relative) throws SQLException {
        if (relative != null) {
            try (var insert = lease.prepareStatement("""
                    INSERT INTO docindex.di_scan_file(scan_id,relative_path,source_key,result)
                    VALUES (?,?,?,'FAILED') ON CONFLICT DO NOTHING
                    """)) {
                bind(insert, id, relative, key(relative));
                insert.executeUpdate();
            }
        }
        update(lease, """
                UPDATE docindex.di_scan SET status='INCOMPLETE',finished_at=now(),error_code='SCAN_FAILED'
                WHERE id=? AND status='RUNNING'
                """, id);
        finished = true;
    }

    public int complete(int files) throws SQLException {
        int pruned = work.transaction(connection -> {
            try (var check = connection.prepareStatement("""
                    SELECT id FROM docindex.di_scan WHERE id=? AND status='RUNNING'
                    AND (SELECT count(*) FROM docindex.di_scan_file WHERE scan_id=? AND result<>'FAILED')=?
                    AND NOT EXISTS (SELECT FROM docindex.di_scan_file WHERE scan_id=? AND result='FAILED')
                    FOR UPDATE
                    """)) {
                bind(check, id, id, files, id);
                try (var row = check.executeQuery()) {
                    if (!row.next()) throw new SQLException("Cannot finish incomplete scan");
                }
            }
            var missing = new ArrayList<Source>();
            if (prune) {
                try (var query = connection.prepareStatement("""
                        SELECT s.id,s.revision,s.active_generation FROM docindex.di_source s
                        WHERE s.collection_id=? AND s.deleted_at IS NULL AND EXISTS (
                            SELECT FROM docindex.di_scan_file f JOIN docindex.di_scan b ON b.id=f.scan_id
                            WHERE b.scope=? AND f.source_id=s.id AND f.revision=s.revision)
                        AND NOT EXISTS (SELECT FROM docindex.di_scan_file f WHERE f.scan_id=? AND f.source_id=s.id)
                        ORDER BY s.id FOR UPDATE OF s
                        """)) {
                    bind(query, collection.id(), scope, id);
                    try (var rows = query.executeQuery()) {
                        while (rows.next()) {
                            missing.add(new Source(rows.getObject(1, UUID.class), rows.getLong(2),
                                    rows.getObject(3, Long.class), false));
                        }
                    }
                }
                for (var source : missing) PostgresIngestRequests.retire(connection, source);
            }
            update(connection, """
                    UPDATE docindex.di_scan SET status='COMPLETE',finished_at=now(),pruned=? WHERE id=?
                    """, missing.size(), id);
            return missing.size();
        });
        finished = true;
        return pruned;
    }

    private void unlock() throws SQLException {
        try (var unlock = lease.prepareStatement("SELECT pg_advisory_unlock(hashtextextended(?, 1))")) {
            bind(unlock, scope);
            unlock.executeQuery().close();
        }
    }

    @Override
    public void close() throws SQLException {
        try (lease) {
            try {
                if (!finished) fail(null);
            } finally {
                unlock();
            }
        }
    }
}
