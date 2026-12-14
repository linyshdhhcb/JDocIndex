package dev.docindex.app.pg;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.app.ArchiveFiles;
import dev.docindex.app.JDocIndex;
import dev.docindex.app.jdbc.*;
import dev.docindex.core.parser.FrozenIndexDocument;
import dev.docindex.store.postgres.*;
import dev.docindex.task.TaskStore.CollectionProfile;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

import static dev.docindex.app.internal.MigrationSql.*;

/** Offline one-way replication of committed heads. The old database remains the rollback image. */
final class H2Cutover {
    private static final ObjectMapper JSON = new ObjectMapper();
    private record Head(String key, UUID source, long revision, UUID job, String request,
                        String pipeline, ArchiveFiles.Ref ref) {}
    private static final String HEADS = """
            SELECT h.src AS source_key,h.generation AS rev,h.active_id,o.source_id,o.last_generation,j.*
            FROM jdi_head_v1 h LEFT JOIN jdi_origin_v1 o ON h.scope_id=o.scope_id AND h.src=o.src
            LEFT JOIN jdi_job_v1 j ON j.scope_id=h.scope_id AND j.src=h.src AND j.generation=h.generation
            WHERE h.scope_id=? ORDER BY h.src
            """;

    static int run(DataSource h2, Path root, DataSource pg, JDocIndex.Config config, String name)
            throws IOException, SQLException {
        if (!(TaskBackend.resolve(h2) instanceof H2Tasks)) throw new IOException("Source must be H2");
        var target = new PostgresCollections(pg).require(config.namespace(), name);
        var from = root.toRealPath();
        var to = Files.createDirectories(config.directory()).toRealPath();
        if (from.startsWith(to) || to.startsWith(from)) throw new IOException("Use separate storage roots");
        for (String part : List.of("artifacts", "snapshots")) {
            var path = to.resolve(part);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !path.toRealPath().equals(path))
                throw new IOException("Unsafe storage root");
        }
        String scope = TaskSnapshot.scope(config.namespace(), name);
        try (var in = h2.getConnection(); var lease = PostgresMaintenance.lease(pg, null, false)) {
            if (lease == null) throw new IOException("Maintenance busy");
            in.setAutoCommit(false);
            in.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            var out = lease.connection();
            CollectionProfile source;
            try (var s = sql(in, "SELECT profile FROM jdi_catalog_v1 WHERE scope_id=? FOR UPDATE", scope);
                 var rows = s.executeQuery()) {
                if (!rows.next()) throw new IOException("Source collection missing");
                source = JSON.readValue(rows.getString(1), CollectionProfile.class);
                if (!target.profileHash().equals(source.profileHash()) || !source.namespace().equals(config.namespace())
                        || !name.equals(source.name())) throw new IOException("Collection profile mismatch");
            }
            var stamp = TaskSnapshot.generation(in, scope);
            var heads = new ArrayList<Head>();
            try (var s = sql(in, HEADS, scope); var r = s.executeQuery()) {
                while (r.next()) {
                    String key = r.getString("source_key");
                    UUID origin = r.getObject("source_id", UUID.class);
                    UUID id = origin != null ? origin : UUID.nameUUIDFromBytes(
                            (scope + ":" + key).getBytes(StandardCharsets.UTF_8));
                    long revision = r.getLong("rev");
                    UUID job = r.getObject("active_id", UUID.class);
                    if (job == null && "DELETED".equals(r.getString("stage"))) {
                        heads.add(new Head(key, id, revision, null, r.getString("request_id"), null, null));
                        continue;
                    }
                    if (job == null || !job.equals(r.getObject("id")) || !"PUBLISHED".equals(r.getString("stage"))
                            || r.getInt("total") != r.getInt("completed") || r.getInt("total") == 0)
                        throw new IOException("Drain workers and resolve pending revisions before cutover");
                    String original = origin != null && r.getLong("last_generation") >= revision ? id.toString() : key;
                    if (r.getString("artifact_source") != null) original = r.getString("artifact_source");
                    var ref = new ArchiveFiles.Ref(new DocumentChunk.Scope(config.namespace(), name, original, revision),
                            r.getString("input_ref"), r.getString("input_name"), r.getLong("input_size"),
                            r.getString("input_hash"), r.getString("artifact"), r.getString("manifest"), r.getString("quality"));
                    heads.add(new Head(key, id, revision, job, r.getString("request_id"), r.getString("pipeline"), ref));
                }
            }
            // Keep all file reads outside the destination transaction.
            for (var h : heads) {
                if (h.job == null || !changed(out, target.id(), source.id(), h)) continue;
                ArchiveFiles.validate(from, h.ref);
                ArchiveFiles.copy(from, to, from.resolve("snapshots").resolve(h.ref.snapshot()));
                try (var files = Files.list(from.resolve("artifacts").resolve(h.ref.artifact()))) {
                    for (var file : files.toList()) ArchiveFiles.copy(from, to, file);
                }
                ArchiveFiles.validate(to, h.ref);
                var chunks = FrozenIndexDocument.read(to.resolve("artifacts"), h.ref.artifact(),
                        h.ref.scope(), h.ref.inputHash()).chunks();
                try (var s = sql(in, "SELECT seq,chunk_json FROM jdi_entry_v1 WHERE job_id=? ORDER BY seq", h.job);
                     var rs = s.executeQuery()) {
                    int seen = 0;
                    while (rs.next()) {
                        if (seen >= chunks.size() || rs.getInt(1) != seen || !chunks.get(seen).equals(
                                JSON.readValue(rs.getString(2), DocumentChunk.class)))
                            throw new IOException("Frozen chunk mismatch");
                        seen++;
                    }
                    if (seen != chunks.size()) throw new IOException("Incomplete frozen document");
                }
            }
            out.setAutoCommit(false);
            try {
                try (var lock = out.createStatement()) {
                    lock.execute("LOCK TABLE docindex.di_source,docindex.di_replica_head IN SHARE ROW EXCLUSIVE MODE NOWAIT");
                }
                int count = 0;
                for (var h : heads) {
                    if (!changed(out, target.id(), source.id(), h)) continue;
                    apply(in, out, target.id(), source, h);
                    count++;
                }
                try (var s = sql(out, "SELECT count(*) FROM docindex.di_source WHERE collection_id=?", target.id());
                     var r = s.executeQuery()) {
                    if (!r.next() || r.getInt(1) != heads.size()) throw new IOException("Unrelated destination sources");
                }
                dev.docindex.rag.jdbc.JdbcRagKeys.transferQuota(in, out, source.namespace(), name);
                try (var latest = h2.getConnection()) {
                    if (!Objects.equals(stamp, TaskSnapshot.generation(latest, scope)))
                        throw new IOException("Source changed during cutover");
                }
                out.commit();
                return count;
            } finally {
                out.rollback();
                out.setAutoCommit(true);
                in.rollback();
            }
        }
    }

    private static boolean changed(Connection c, UUID collection, UUID origin, Head h) throws SQLException, IOException {
        try (var s = sql(c, """
                SELECT s.id,s.revision,s.active_generation,s.deleted_at,r.origin,r.revision,r.active_job,j.id
                FROM docindex.di_source s LEFT JOIN docindex.di_replica_head r ON s.id=r.source_id
                LEFT JOIN docindex.di_job j ON j.source_id=s.id AND j.generation=s.active_generation
                WHERE s.collection_id=? AND s.source_key=?
                """, collection, h.key); var r = s.executeQuery()) {
            if (!r.next()) return true;
            if (!h.source.equals(r.getObject(1)) || !origin.equals(r.getObject(5)) || r.getLong(2) != r.getLong(6)
                    || !Objects.equals(r.getObject(7), r.getObject(8)) || h.revision < r.getLong(2)
                    || h.revision == r.getLong(2) && !Objects.equals(h.job, r.getObject(7)))
                throw new IOException("Replica diverged or stale source");
            return h.revision > r.getLong(2);
        }
    }

    private static void apply(Connection in, Connection out, UUID collection, CollectionProfile source, Head h)
            throws SQLException, IOException {
        update(out, """
                INSERT INTO docindex.di_source(id,collection_id,source_key) VALUES(?,?,?)
                ON CONFLICT (id) DO NOTHING
                """, h.source, collection, h.key);
        update(out, """
                UPDATE docindex.di_generation SET state='RETIRED',retired_at=now()
                WHERE source_id=? AND state='PUBLISHED'
                """, h.source);
        if (h.job != null) publish(in, out, collection, source, h);
        if (1 != update(out, """
                UPDATE docindex.di_source SET revision=?,active_generation=?,
                    deleted_at=CASE WHEN ? THEN now() ELSE NULL END
                WHERE id=? AND collection_id=? AND source_key=? AND revision<?
                """, h.revision, h.job == null ? null : h.revision, h.job == null, h.source, collection, h.key, h.revision))
            throw new IOException("Replica source collision");
        update(out, """
                INSERT INTO docindex.di_replica_head VALUES(?,?,?,?)
                ON CONFLICT (source_id) DO UPDATE SET revision=excluded.revision,active_job=excluded.active_job
                """, h.source, source.id(), h.revision, h.job);
        if (h.job == null) {
            update(out, """
                    INSERT INTO docindex.di_request(namespace,operation,idempotency_key,request_hash,source_id,
                        deletion_revision,result) VALUES(?,'DELETE',?,?,?,?,'DELETED')
                    """, source.namespace(), h.request, PostgresHashes.hash(collection.toString(), h.key), h.source, h.revision);
        }
    }

    private static void publish(Connection in, Connection out, UUID collection, CollectionProfile p, Head h)
            throws SQLException, IOException {
        var ref = h.ref;
        String metadata = PostgresHashes.hash(ref.name());
        String pipeline = PostgresHashes.hash(h.pipeline, p.profileHash());
        update(out, """
                INSERT INTO docindex.di_generation(source_id,collection_id,generation,snapshot_ref,input_hash,
                    input_bytes,input_name,metadata_hash,pipeline_hash,state,manifest_hash,published_at,artifact_source)
                VALUES(?,?,?,?,?,?,?,?,?,'PUBLISHED',?,now(),?)
                """, h.source, collection, h.revision, ref.snapshot(), ref.inputHash(), ref.size(), ref.name(),
                metadata, pipeline, ref.manifest(), ref.scope().sourceId());
        update(out, """
                INSERT INTO docindex.di_job(id,source_id,generation,dispatch_seq,active_task_instance,business_status)
                VALUES(?,?,?,2,?,'PUBLISHED')
                """, h.job, h.source, h.revision, h.job + ":2");
        update(out, "INSERT INTO docindex.di_outbox(job_id,dispatch_seq,task_instance,delivery_status) VALUES(?,2,?,'CLOSED')",
                h.job, h.job + ":2");
        int count = 0;
        try (var s = sql(in, """
                SELECT e.seq,e.chunk_json,COALESCE(v.data,e.embedding),e.provenance,j.total
                FROM jdi_entry_v1 e JOIN jdi_job_v1 j ON j.id=e.job_id
                LEFT JOIN jdi_payload_v1 v ON v.hash=e.payload WHERE e.job_id=? ORDER BY e.seq
                """, h.job); var r = s.executeQuery();
             var insert = sql(out, """
                INSERT INTO docindex.di_chunk VALUES(?,?,?,?,?,?,?::jsonb,?::public.vector,?,?)
                """)) {
            int expected = 0;
            while (r.next()) {
                expected = r.getInt(5);
                var chunk = JSON.readValue(r.getString(2), DocumentChunk.class);
                if (r.getInt(1) != count || chunk.ordinal() != count) throw new IOException("Non-contiguous vectors");
                var raw = r.getBytes(3);
                if (raw == null || raw.length != 4 * p.dimensions()) throw new IOException("Bad dimensions");
                float[] vector = new float[p.dimensions()];
                ByteBuffer.wrap(raw).asFloatBuffer().get(vector);
                Object[] args = {collection, h.source, h.revision, count, chunk.id(), chunk.text(), r.getString(4),
                        Arrays.toString(vector), p.dimensions(), p.profileHash()};
                for (int i = 0; i < args.length; i++) insert.setObject(i + 1, args[i]);
                insert.addBatch();
                if (++count % 64 == 0) insert.executeBatch();
            }
            if (count == 0 || count != expected) throw new IOException("Incomplete vectors");
            if (count % 64 != 0) insert.executeBatch();
        }
        update(out, """
                INSERT INTO docindex.di_checkpoint(job_id,artifact_ref,manifest_hash,quality_hash,chunk_count,
                    completed_chunks,reviewable,stage,pipeline_hash,generation) VALUES(?,?,?,?,?,?,true,'PUBLISHED',?,?)
                """, h.job, ref.artifact(), ref.manifest(), ref.quality(), count, count, pipeline, h.revision);
        update(out, """
                INSERT INTO docindex.di_request(namespace,operation,idempotency_key,request_hash,source_id,
                    generation,job_id,result) VALUES(?,'INGEST',?,?,?,?,?,'ACCEPTED')
                """, p.namespace(), h.request, PostgresHashes.hash(collection.toString(), h.key, ref.inputHash(),
                metadata, pipeline), h.source, h.revision, h.job);
        try (var s = sql(in, "SELECT * FROM jdi_action_v1 WHERE job_id=? AND kind='APPROVE'", h.job);
             var r = s.executeQuery()) {
            if (r.next()) update(out, """
                    INSERT INTO docindex.di_review(job_id,quality_hash,actor,dispatch_seq,created_at,namespace,
                        generation,request_key,decision,reason) VALUES(?,?,?,2,?,?,?,?,'APPROVE',?)
                    """, h.job, ref.quality(), r.getString("actor"), r.getTimestamp("created_at"), p.namespace(),
                    h.revision, r.getString("request_id"), r.getString("reason"));
        }
    }
}
