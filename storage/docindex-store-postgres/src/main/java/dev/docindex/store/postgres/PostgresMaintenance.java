package dev.docindex.store.postgres;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dev.docindex.store.postgres.PostgresIndexWork.bind;
import static dev.docindex.store.postgres.PostgresIndexWork.update;

/** Durable GC intent precedes removal. File access never holds a row lock. */
public final class PostgresMaintenance {
    private final DataSource db;
    private final PostgresIndexWork work;

    public PostgresMaintenance(DataSource db) {
        this.db = db;
        this.work = new PostgresIndexWork(db);
    }

    public record Candidate(UUID job, String snapshot, String artifact) {}

    private static final String CANDIDATES = """
            SELECT j.id, g.snapshot_ref, p.artifact_ref FROM docindex.di_source s
            JOIN docindex.di_generation g ON s.id=g.source_id
            JOIN docindex.di_job j USING(source_id,generation)
            LEFT JOIN docindex.di_checkpoint p ON p.job_id=j.id
            WHERE g.collection_id=? AND g.state IN ('ABANDONED','RETIRED') AND g.purged_at IS NULL
                AND s.active_generation IS DISTINCT FROM g.generation
                AND j.business_status IN ('PUBLISHED','SUPERSEDED','CANCELLED','FAILED')
                AND (g.gc_started_at IS NOT NULL OR COALESCE(g.retired_at,j.updated_at) <= now()-make_interval(days=>?))
                AND NOT (j.business_status='FAILED' AND s.revision=g.generation
                    AND j.error_code IN ('INDEX_EXECUTION_FAILED','DELIVERY_EXHAUSTED')
                    AND (SELECT count(*) FROM docindex.di_recovery h WHERE h.job_id=j.id)<3)
                AND NOT EXISTS (SELECT FROM docindex_queue.scheduled_tasks t JOIN docindex.di_outbox o
                    ON o.task_instance=t.task_instance WHERE o.job_id=j.id)
            """;

    public List<UUID> candidates(UUID collection, int days) throws SQLException {
        if (days < 0 || days > 36500) throw new IllegalArgumentException("Invalid retention days");
        var jobs = new ArrayList<UUID>();
        try (var conn = db.getConnection(); var query = conn.prepareStatement(CANDIDATES)) {
            bind(query, collection, days);
            try (var rows = query.executeQuery()) {
                while (rows.next()) jobs.add(rows.getObject(1, UUID.class));
            }
        }
        return List.copyOf(jobs);
    }

    public Candidate mark(UUID collection, UUID job, int days) throws SQLException {
        return work.transaction(connection -> {
            try (var lock = connection.prepareStatement("""
                    SELECT s.id FROM docindex.di_source s JOIN docindex.di_job j ON s.id=j.source_id
                    WHERE j.id=? AND s.collection_id=? FOR UPDATE OF s
                    """)) {
                bind(lock, job, collection);
                try (var rows = lock.executeQuery()) {
                    if (!rows.next()) return null;
                }
            }
            try (var query = connection.prepareStatement(CANDIDATES + " AND j.id=? FOR UPDATE OF j")) {
                bind(query, collection, days, job);
                try (var row = query.executeQuery()) {
                    if (!row.next()) return null;
                    String snapshot = row.getString(2);
                    String artifact = row.getString(3);
                    update(connection, """
                            UPDATE docindex.di_generation g SET gc_started_at=COALESCE(gc_started_at,now())
                            FROM docindex.di_job j WHERE j.id=? AND j.source_id=g.source_id AND j.generation=g.generation
                            """, job);
                    try (var shared = connection.prepareStatement("""
                            SELECT bool_or(snapshot_ref=?), bool_or(artifact_ref=?) FROM docindex.di_artifact
                            WHERE job_id<>? AND purged_at IS NULL AND (snapshot_ref=? OR artifact_ref=?)
                            """)) {
                        bind(shared, snapshot, artifact, job, snapshot, artifact);
                        try (var refs = shared.executeQuery()) {
                            refs.next();
                            return new Candidate(job, refs.getBoolean(1) ? null : snapshot,
                                    refs.getBoolean(2) ? null : artifact);
                        }
                    }
                }
            }
        });
    }

    public void finish(Candidate candidate) throws SQLException {
        work.transaction(connection -> {
            try (var lock = connection.prepareStatement("""
                    SELECT s.id FROM docindex.di_source s JOIN docindex.di_job j ON j.source_id=s.id
                    WHERE j.id=? FOR UPDATE OF s
                    """)) {
                bind(lock, candidate.job());
                try (var rows = lock.executeQuery()) {
                    if (!rows.next()) throw new SQLException("Missing maintenance source");
                }
            }
            try (var delete = connection.prepareStatement("""
                    DELETE FROM docindex.di_chunk_revision c USING docindex.di_artifact a
                    WHERE a.job_id=? AND a.gc_started_at IS NOT NULL AND a.purged_at IS NULL
                        AND c.source_id=a.source_id AND c.generation=a.generation
                    """)) {
                bind(delete, candidate.job());
                delete.executeUpdate();
            }
            try (var gc = connection.prepareStatement("""
                    DELETE FROM docindex.di_chunk_payload p USING docindex.di_job j
                    WHERE j.id=? AND p.source_id=j.source_id AND NOT EXISTS (
                        SELECT 1 FROM docindex.di_chunk_revision r
                        WHERE r.source_id=p.source_id AND r.payload=p.digest AND r.dimensions=p.dimensions)
                    """)) {
                bind(gc, candidate.job());
                gc.executeUpdate();
            }
            update(connection, """
                    UPDATE docindex.di_generation g SET purged_at=now() FROM docindex.di_job j
                    WHERE j.id=? AND j.source_id=g.source_id AND j.generation=g.generation
                        AND g.gc_started_at IS NOT NULL AND g.purged_at IS NULL
                    """, candidate.job());
            return null;
        });
    }

    public int expireCache(UUID collection, int days) throws SQLException {
        try (var conn = db.getConnection(); var statement = conn.prepareStatement("""
                DELETE FROM docindex.di_embedding_cache WHERE collection_id=? AND created_at<now()-make_interval(days=>?)
                """)) {
            bind(statement, collection, days);
            return statement.executeUpdate();
        }
    }

    /** Transaction-free session lock. Backups and GC share a single maintenance key. */
    public static Lease lease(DataSource db, UUID job, boolean shared) throws SQLException {
        var connection = db.getConnection();
        String key = job == null ? "docindex-maintenance" : job.toString();
        String sql = shared ? "SELECT pg_try_advisory_lock_shared(hashtextextended(?,2))"
                : "SELECT pg_try_advisory_lock(hashtextextended(?,2))";
        try (var stmt = connection.prepareStatement(sql)) {
            bind(stmt, key);
            try (var row = stmt.executeQuery()) {
                row.next();
                if (row.getBoolean(1)) return new Lease(connection, key, shared);
            }
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        connection.close();
        return null;
    }

    public record Lease(Connection connection, String key, boolean shared) implements AutoCloseable {
        @Override
        public void close() throws SQLException {
            String sql = shared ? "SELECT pg_advisory_unlock_shared(hashtextextended(?,2))"
                    : "SELECT pg_advisory_unlock(hashtextextended(?,2))";
            try (connection; var stmt = connection.prepareStatement(sql)) {
                bind(stmt, key);
                stmt.executeQuery().close();
            }
        }
    }
}
