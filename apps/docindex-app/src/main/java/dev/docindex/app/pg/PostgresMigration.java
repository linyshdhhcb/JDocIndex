package dev.docindex.app.pg;

import dev.docindex.app.*;
import dev.docindex.app.jdbc.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.core.parser.FrozenIndexDocument;
import dev.docindex.store.postgres.*;
import dev.docindex.store.postgres.PostgresCollections.CollectionProfile;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static dev.docindex.app.jdbc.JdbcJobs.*;
import static dev.docindex.app.internal.MigrationSql.*;

/** Offline copy. No source rows or files are modified. Only a fully validated collection becomes visible. */
final class PostgresMigration {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GENERATIONS = """
            SELECT a.*,s.source_key,j.business_status,j.created_at,j.cancel_requested,
                   p.completed_chunks,p.chunk_count,r.actor,r.decision,j.error_code
            FROM docindex.di_artifact a JOIN docindex.di_job j ON a.job_id=j.id
            JOIN docindex.di_source s ON s.id=a.source_id
            LEFT JOIN docindex.di_checkpoint p ON p.job_id=j.id
            LEFT JOIN docindex.di_review r ON r.job_id=j.id
            WHERE a.collection_id=? ORDER BY a.job_id
            """;

    static int run(DataSource pg, Path root, DataSource target, JDocIndex.Config config,
                   JobEmbeddings binding, String name) throws IOException, SQLException {
        if (!(TaskBackend.resolve(target) instanceof H2Tasks)) throw new IllegalArgumentException("destination must be H2");
        Path from = root.toRealPath();
        Path to = Files.createDirectories(config.directory()).toRealPath();
        if (from.startsWith(to) || to.startsWith(from)) throw new IOException("use separate data directories");
        for (var part : List.of("artifacts", "snapshots")) {
            var path = to.resolve(part);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !path.toRealPath().equals(path))
                throw new IOException("unsafe destination");
        }
        var profile = new PostgresCollections(pg).require(config.namespace(), name);
        var jobs = new JdbcCatalog(target, config, binding).jobs(PostgresMapping.task(profile), null);
        var version = TaskSettings.pipeline(config.options()).version();
        String json = JSON.writeValueAsString(profile);
        try (var guard = PostgresMaintenance.lease(pg, null, false); var out = target.getConnection()) {
            if (guard == null) throw new IOException("maintenance busy");
            var in = guard.connection();
            try (var s = sql(out, "SELECT 1 FROM jdi_profile_v1 WHERE scope_id=?", jobs.scope);
                 var r = s.executeQuery()) {
                if (r.next()) throw new IOException("destination collection already exists");
            }
            try (var stmt = out.createStatement()) {
                stmt.execute("""
                        CREATE LOCAL TEMPORARY TABLE staged_chunks(
                         job_id UUID, seq INT, chunk_json TEXT, embedding BYTEA, provenance TEXT, PRIMARY KEY(job_id,seq))
                        """);
            }
            try {
                return transfer(in, out, profile, from, to, jobs, version, json);
            } finally {
                try (var stmt = out.createStatement()) { stmt.execute("DROP TABLE staged_chunks"); }
            }
        }
    }

    private static int transfer(Connection in, Connection out, CollectionProfile profile, Path from, Path to,
                                JdbcJobs jobs, String version, String json) throws SQLException, IOException {
        String name = profile.name();
        var stamp = stamp(in, profile.id());
        try (var s = sql(in, GENERATIONS, profile.id()); var rows = s.executeQuery()) {
            while (rows.next()) stage(in, out, rows, profile, from, to);
        }
        in.setAutoCommit(false);
        out.setAutoCommit(false);
        try {
            try (var lock = in.createStatement()) {
                lock.execute("""
                        LOCK TABLE docindex.di_source,docindex.di_job,docindex.di_generation,docindex.di_checkpoint,
                        docindex.di_chunk,docindex.di_request,docindex.di_review,docindex.di_recovery,
                        docindex.di_collection,jdi_budget_v1 IN SHARE MODE NOWAIT
                        """);
            }
            if (!stamp.equals(stamp(in, profile.id()))) throw new IOException("source changed during migration");
            dev.docindex.rag.jdbc.JdbcRagKeys.transferQuota(in, out, profile.namespace(), name);
            jobs.profile(out, true);
            update(out, "INSERT INTO jdi_catalog_v1 VALUES (?,?,?,?)", jobs.scope, profile.namespace(), name, json);
            int count = publish(in, out, jobs, profile, version);
            out.commit();
            return count;
        } finally {
            try { out.rollback(); } finally { in.rollback(); in.setAutoCommit(true); }
        }
    }

    private static String stamp(Connection c, UUID id) throws SQLException {
        try (var s = sql(c, """
                SELECT md5(coalesce(string_agg(s.xmin::text || ':' || coalesce(j.xmin::text,'') || ':' ||
                coalesce(g.xmin::text,'') || ':' || coalesce(p.xmin::text,''),',' ORDER BY s.id,j.id),''))
                FROM docindex.di_source s LEFT JOIN docindex.di_generation g ON g.source_id=s.id
                LEFT JOIN docindex.di_job j USING(source_id,generation)
                LEFT JOIN docindex.di_checkpoint p ON p.job_id=j.id WHERE s.collection_id=?
                """, id); var r = s.executeQuery()) { r.next(); return r.getString(1); }
    }

    private static void stage(Connection in, Connection out, ResultSet r, CollectionProfile profile, Path from, Path to)
            throws SQLException, IOException {
        if ("RUNNING".equals(r.getString("business_status")) ||
                (r.getBoolean("cancel_requested") && !"CANCELLED".equals(r.getString("business_status"))))
            throw new IOException("drain workers and cancellations before migration");
        if (r.getTimestamp("purged_at") != null) return;
        if (r.getTimestamp("gc_started_at") != null) throw new IOException("finish pending GC");
        var ref = new ArchiveFiles.Ref(new DocumentChunk.Scope(profile.namespace(), profile.name(),
                r.getString("artifact_source"), r.getLong("generation")), r.getString("snapshot_ref"),
                r.getString("input_name"), r.getLong("input_bytes"), r.getString("input_hash"),
                r.getString("artifact_ref"), r.getString("manifest_hash"), r.getString("quality_hash"));
        ArchiveFiles.validate(from, ref);
        ArchiveFiles.copy(from, to, from.resolve("snapshots").resolve(ref.snapshot()));
        if (ref.artifact() != null) {
            try (var files = Files.list(from.resolve("artifacts").resolve(ref.artifact()))) {
                for (var file : files.toList()) ArchiveFiles.copy(from, to, file);
            }
        }
        ArchiveFiles.validate(to, ref);
        if (ref.artifact() == null) {
            if ("PUBLISHED".equals(r.getString("business_status"))) throw new IOException("missing frozen document");
            return;
        }
        var chunks = FrozenIndexDocument.read(to.resolve("artifacts"), ref.artifact(), ref.scope(), ref.inputHash()).chunks();
        int expected = r.getInt("completed_chunks");
        if (chunks.size() != r.getInt("chunk_count") ||
                ("PUBLISHED".equals(r.getString("business_status")) && expected != chunks.size()))
            throw new IOException("inconsistent checkpoint");
        int offset = 0;
        while (offset < expected) {
            try (var s = sql(in, """
                    SELECT ordinal,id,content,embedding::text,profile_hash,provenance::text FROM docindex.di_chunk
                    WHERE source_id=? AND generation=? AND ordinal>=? ORDER BY ordinal LIMIT 64
                    """, r.getObject("source_id"), r.getLong("generation"), offset);
                 var rows = s.executeQuery();
                 var insert = sql(out, "INSERT INTO staged_chunks VALUES(?,?,?,?,?)")) {
                int start = offset;
                while (rows.next()) {
                    if (offset >= expected) throw new IOException("unexpected vector");
                    var chunk = chunks.get(offset);
                    if (offset != rows.getInt(1) || !chunk.id().equals(rows.getString(2))
                            || !chunk.text().equals(rows.getString(3)) || !profile.profileHash().equals(rows.getString(5)))
                        throw new IOException("vector identity mismatch");
                    String vector = rows.getString(4);
                    var values = vector.substring(1, vector.length() - 1).split(",");
                    if (values.length != profile.dimensions()) throw new IOException("vector dimension mismatch");
                    var bytes = ByteBuffer.allocate(values.length * 4);
                    for (var value : values) bytes.putFloat(Float.parseFloat(value));
                    insert.setObject(1, r.getObject("job_id"));
                    insert.setInt(2, offset++);
                    insert.setString(3, JSON.writeValueAsString(chunk));
                    insert.setBytes(4, bytes.array());
                    insert.setString(5, rows.getString(6));
                    insert.addBatch();
                }
                if (start == offset) throw new IOException("missing vector");
                insert.executeBatch();
            }
        }
    }

    private static int publish(Connection in, Connection out, JdbcJobs jobs, CollectionProfile profile, String version)
            throws SQLException, IOException {
        String scope = jobs.scope;
        dev.docindex.app.jdbc.TaskSnapshot.invalidate(out, scope);
        try (var s = sql(in, """
                SELECT s.*,j.id active FROM docindex.di_source s LEFT JOIN docindex.di_job j
                ON s.id=j.source_id AND s.active_generation=j.generation AND s.deleted_at IS NULL
                WHERE s.collection_id=?
                """, profile.id()); var r = s.executeQuery()) {
            while (r.next()) {
                update(out, "INSERT INTO jdi_head_v1 VALUES(?,?,?,?)",
                        scope, r.getString("source_key"), r.getLong("revision"), r.getObject("active"));
                update(out, "INSERT INTO jdi_origin_v1 VALUES(?,?,?,?)",
                        scope, r.getString("source_key"), r.getObject("id"), r.getLong("revision"));
            }
        }
        int count = 0;
        try (var s = sql(in, GENERATIONS, profile.id()); var r = s.executeQuery()) {
            while (r.next()) {
                boolean purged = r.getTimestamp("purged_at") != null;
                String state = switch (r.getString("business_status")) {
                    case "ACCEPTED" -> "READY";
                    case "FAILED" -> "REJECT".equals(r.getString("decision")) ? "REJECTED" : "FAILED";
                    case "PUBLISHED", "SUPERSEDED", "CANCELLED", "REVIEW_REQUIRED" -> r.getString("business_status");
                    default -> throw new IOException("unsupported job state");
                };
                boolean matches = PostgresHashes.hash(version, profile.profileHash()).equals(r.getString("pipeline_hash"));
                if (!matches && Set.of("READY","REVIEW_REQUIRED","FAILED").contains(state) && !purged)
                    throw new IOException("pending job pipeline mismatch");
                update(out, """
                        INSERT INTO jdi_job_v1(id,scope_id,src,generation,request_id,stage,input_ref,input_name,
                          input_size,input_hash,pipeline,artifact,manifest,quality,reviewer,completed,total,created_at)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """, r.getObject("job_id"), scope, r.getString("source_key"), r.getLong("generation"),
                        UUID.randomUUID().toString(), purged ? "PURGED" : state, purged ? null : r.getString("snapshot_ref"),
                        r.getString("input_name"), r.getLong("input_bytes"), r.getString("input_hash"),
                        matches ? version : r.getString("pipeline_hash"), purged ? null : r.getString("artifact_ref"),
                        r.getString("manifest_hash"), r.getString("quality_hash"), r.getString("actor"),
                        r.getInt("completed_chunks"), r.getInt("chunk_count"), r.getTimestamp("created_at"));
                update(out, "UPDATE jdi_job_v1 SET artifact_source=? WHERE id=?",
                        r.getString("artifact_source"), r.getObject("job_id"));
                count++;
            }
        }
        update(out, "INSERT INTO jdi_entry_v1(job_id,seq,chunk_json,embedding,provenance) SELECT * FROM staged_chunks");
        try (var s = sql(in, """
                SELECT j.id,r.decision,r.request_key,r.actor,r.quality_hash,r.reason,
                    coalesce(r.dispatch_seq,j.dispatch_seq+1),r.created_at
                FROM docindex.di_review r JOIN docindex.di_job j ON j.id=r.job_id
                JOIN docindex.di_source s ON s.id=j.source_id WHERE s.collection_id=?
                UNION ALL SELECT j.id,'RETRY',h.request_key,h.actor,NULL,h.reason,h.dispatch_seq,h.created_at
                FROM docindex.di_recovery h JOIN docindex.di_job j ON j.id=h.job_id
                JOIN docindex.di_source s ON s.id=j.source_id WHERE s.collection_id=?
                """, profile.id(), profile.id()); var r = s.executeQuery()) {
            while (r.next()) update(out, "INSERT INTO jdi_action_v1 VALUES (?,?,?,?,?,?,?,?)",
                    r.getObject(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6),
                    r.getLong(7),r.getTimestamp(8));
        }
        try (var s = sql(in, """
                SELECT q.*,s.source_key,j.id mapped FROM docindex.di_request q JOIN docindex.di_source s
                ON s.id=q.source_id LEFT JOIN docindex.di_job j ON j.source_id=q.source_id AND j.generation=q.generation
                WHERE s.collection_id=?
                """, profile.id()); var r = s.executeQuery()) {
            while (r.next()) {
                var id = r.getObject("mapped", UUID.class);
                if ("DELETE".equals(r.getString("operation"))) {
                    id = UUID.randomUUID();
                    update(out, """
                            INSERT INTO jdi_job_v1(id,scope_id,src,generation,request_id,stage)
                            VALUES(?,?,?,?,?,'DELETED')
                            """, id, scope, r.getString("source_key"), r.getLong("deletion_revision"), id.toString());
                }
                update(out, "INSERT INTO jdi_alias_v1 VALUES(?,?,?,?,?)", scope, r.getString("operation"),
                        r.getString("idempotency_key"), id, r.getString("result"));
            }
        }
        return count;
    }
}
