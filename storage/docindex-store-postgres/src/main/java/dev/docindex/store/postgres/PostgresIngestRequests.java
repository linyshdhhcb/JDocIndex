package dev.docindex.store.postgres;

import dev.docindex.api.InputSnapshot;
import dev.docindex.store.postgres.PostgresCollections.CollectionProfile;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

import static dev.docindex.store.postgres.PostgresIndexWork.bind;
import static dev.docindex.store.postgres.PostgresIndexWork.update;
import static dev.docindex.store.postgres.PostgresCollections.requireName;

/** Accepts a frozen input and records its business job and dispatch in one transaction. */
public final class PostgresIngestRequests {
    private static final String READ_REQUEST = """
            SELECT request_hash, source_id, generation, job_id, result FROM docindex.di_request
            WHERE namespace = ? AND operation = 'INGEST' AND idempotency_key = ?
            """;
    private static final String INSERT_SOURCE = """
            INSERT INTO docindex.di_source (id, collection_id, source_key) VALUES (?, ?, ?)
            ON CONFLICT (collection_id, source_key) DO NOTHING
            """;
    private static final String LOCK_SOURCE = """
            SELECT id, revision, active_generation, deleted_at IS NOT NULL FROM docindex.di_source
            WHERE collection_id = ? AND source_key = ? FOR UPDATE
            """;
    private static final String READ_GENERATION = """
            SELECT input_hash, metadata_hash, pipeline_hash, j.id,
                   j.business_status IN ('ACCEPTED', 'RUNNING', 'REVIEW_REQUIRED') AND NOT j.cancel_requested
            FROM docindex.di_generation g
            JOIN docindex.di_job j ON j.source_id = g.source_id AND j.generation = g.generation
            WHERE g.source_id = ? AND g.generation = ?
            """;
    private static final String ADVANCE_SOURCE = """
            UPDATE docindex.di_source SET revision = ?,
                active_generation = CASE WHEN deleted_at IS NULL THEN active_generation ELSE NULL END,
                deleted_at = NULL WHERE id = ?
            """;
    private static final String INSERT_GENERATION = """
            INSERT INTO docindex.di_generation (source_id, collection_id, generation, snapshot_ref, input_hash,
                input_bytes, input_name, metadata_hash, pipeline_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String INSERT_JOB = """
            INSERT INTO docindex.di_job (id, source_id, generation, dispatch_seq, active_task_instance)
            VALUES (?, ?, ?, 1, ?)
            """;
    private static final String INSERT_OUTBOX = """
            INSERT INTO docindex.di_outbox (job_id, dispatch_seq, task_instance) VALUES (?, 1, ?)
            """;
    private static final String INSERT_REQUEST = """
            INSERT INTO docindex.di_request
                (namespace, operation, idempotency_key, request_hash, source_id, generation, job_id, result)
            VALUES (?, 'INGEST', ?, ?, ?, ?, ?, ?)
            """;
    private static final String READ_JOB = """
            SELECT j.id, j.source_id, s.source_key, c.name, j.generation, j.dispatch_seq, j.business_status,
                   j.error_code, o.delivery_status, s.active_generation = j.generation AND s.deleted_at IS NULL,
                   COALESCE(o.attempts, 0), o.last_error, p.artifact_ref, p.quality_hash,
                   COALESCE(p.completed_chunks, 0), COALESCE(p.chunk_count, 0), COALESCE(p.stage, 'SNAPSHOT'),
                   CASE WHEN q.task_instance IS NULL THEN 'ABSENT' WHEN q.picked THEN 'PICKED' ELSE 'WAITING' END,
                   (SELECT count(*) FROM docindex.di_recovery h WHERE h.job_id = j.id)
            FROM docindex.di_job j
            JOIN docindex.di_source s ON s.id = j.source_id
            JOIN docindex.di_collection c ON c.id = s.collection_id
            LEFT JOIN docindex.di_outbox o ON o.job_id = j.id AND o.dispatch_seq = j.dispatch_seq
            LEFT JOIN docindex.di_checkpoint p ON p.job_id = j.id
            LEFT JOIN docindex_queue.scheduled_tasks q ON q.task_name='docindex-index'
                AND q.task_instance=j.active_task_instance
            WHERE c.namespace = ? AND j.id = ?
            """;

    private final DataSource dataSource;

    private final PostgresIndexWork.Fence fence;

    public PostgresIngestRequests(DataSource dataSource) {
        this(dataSource, null);
    }

    public PostgresIngestRequests(DataSource dataSource, PostgresIndexWork.Fence fence) {
        this.fence = fence;
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    public Submission accept(CollectionProfile collection, String sourceKey, String idempotencyKey,
                             Path snapshotRoot, InputSnapshot snapshot, String pipelineVersion) throws SQLException {
        return accept(collection, sourceKey, idempotencyKey, snapshotRoot, snapshot, pipelineVersion, null);
    }

    Submission accept(CollectionProfile collection, String sourceKey, String idempotencyKey,
                      Path snapshotRoot, InputSnapshot snapshot, String pipelineVersion,
                      PostgresScan.FileRecord entry) throws SQLException {
        requireName(sourceKey, "Source key");
        requireName(idempotencyKey, "Idempotency key");
        requireName(pipelineVersion, "Pipeline version");
        var root = snapshotRoot.toAbsolutePath().normalize();
        if (!snapshot.path().startsWith(root) || snapshot.path().equals(root)) {
            throw new IllegalArgumentException("Snapshot must be located inside the configured snapshot directory");
        }
        String ref = root.relativize(snapshot.path()).toString().replace(root.getFileSystem().getSeparator(), "/");
        var identity = new ContentIdentity(snapshot.sha256(), PostgresHashes.hash(snapshot.originalFileName()),
                PostgresHashes.hash(pipelineVersion, collection.profileHash()));
        String requestHash = PostgresHashes.hash(collection.id().toString(), sourceKey, identity.inputHash(),
                identity.metadataHash(), identity.pipelineHash());
        try (var connection = dataSource.getConnection()) {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            connection.setAutoCommit(false);
            try {
                // Serialize the same key even when conflicting requests target different sources.
                lockRequest(connection, "INGEST", collection.namespace(), idempotencyKey);
                var existing = existingRequest(connection, collection.namespace(), idempotencyKey, requestHash);
                if (existing != null) {
                    if (fence != null) fence.verify(dataSource, connection);
                    connection.commit();
                    return new Submission(existing, false);
                }
                var source = lockSource(connection, collection.id(), sourceKey);
                var result = reusableResult(connection, source, identity);
                boolean retained = result == null;
                if (retained) {
                    result = createJob(connection, collection.id(), source, ref, snapshot, identity);
                }
                if (entry != null) {
                    entry.record(connection, sourceKey, result, retained ? result.generation() : source.revision());
                }
                insertRequest(connection, collection.namespace(), idempotencyKey, requestHash, result);
                if (fence != null) fence.verify(dataSource, connection);
                connection.commit();
                return new Submission(result, retained);
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }

    public record Deletion(String status, UUID sourceId, long revision) {}

    public Deletion delete(CollectionProfile collection, String sourceKey, String key) throws SQLException {
        requireName(sourceKey, "Source key");
        requireName(key, "Idempotency key");
        return new PostgresIndexWork(dataSource, fence).transaction(connection -> {
            String hash = PostgresHashes.hash(collection.id().toString(), sourceKey);
            lockRequest(connection, "DELETE", collection.namespace(), key);
            try (var query = connection.prepareStatement("""
                    SELECT request_hash, source_id, deletion_revision FROM docindex.di_request
                    WHERE namespace = ? AND operation = 'DELETE' AND idempotency_key = ?
                    """)) {
                bind(query, collection.namespace(), key);
                try (var row = query.executeQuery()) {
                    if (row.next()) {
                        if (!hash.equals(row.getString(1))) {
                            throw new IllegalArgumentException("Conflicting delete request");
                        }
                        return new Deletion("DELETED", row.getObject(2, UUID.class), row.getLong(3));
                    }
                }
            }
            var source = lockSource(connection, collection.id(), sourceKey);
            var deleted = retire(connection, source);
            update(connection, """
                    INSERT INTO docindex.di_request
                        (namespace,operation,idempotency_key,request_hash,source_id,deletion_revision,result)
                    VALUES (?,'DELETE',?,?,?,?,'DELETED')
                    """, collection.namespace(), key, hash, source.id(), deleted.revision());
            return deleted;
        });
    }

    static Deletion retire(Connection connection, Source source) throws SQLException {
        PostgresIndexWork.stopPending(connection, source.id(), source.revision(), true);
        if (source.activeGeneration() != null) {
            update(connection, """
                    UPDATE docindex.di_generation SET state = 'RETIRED', retired_at = now()
                    WHERE source_id = ? AND generation = ? AND state = 'PUBLISHED'
                    """, source.id(), source.activeGeneration());
        }
        update(connection, """
                UPDATE docindex.di_source SET revision = revision + 1, deleted_at = now(), active_generation = NULL
                WHERE id = ?
                """, source.id());
        return new Deletion("DELETED", source.id(), Math.incrementExact(source.revision()));
    }

    public JobInfo requireJob(String namespace, UUID jobId) throws SQLException {
        try (var connection = dataSource.getConnection(); var query = connection.prepareStatement(READ_JOB)) {
            query.setString(1, namespace);
            query.setObject(2, jobId);
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    throw new IllegalArgumentException("Job does not exist in this namespace");
                }
                return new JobInfo(row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getString(3),
                        row.getString(4), row.getLong(5), row.getLong(6), row.getString(7), row.getString(8),
                        row.getString(9), row.getBoolean(10), row.getInt(11), row.getString(12),
                        row.getString(13), row.getString(14), row.getInt(15), row.getInt(16),
                        row.getString(17), row.getString(18), row.getInt(19));
            }
        }
    }

    static void lockRequest(Connection connection, String operation, String namespace, String key) throws SQLException {
        try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            lock.setString(1, PostgresHashes.hash(operation, namespace, key));
            lock.executeQuery().close();
        }
    }

    private static IngestResult existingRequest(Connection connection, String namespace, String key, String hash)
            throws SQLException {
        try (var query = connection.prepareStatement(READ_REQUEST)) {
            query.setString(1, namespace);
            query.setString(2, key);
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    return null;
                }
                if (!hash.equals(row.getString(1))) {
                    throw new IllegalArgumentException("Idempotency key is already bound to a different ingest request");
                }
                return new IngestResult(row.getString(5), row.getObject(2, UUID.class), row.getLong(3),
                        row.getObject(4, UUID.class));
            }
        }
    }

    private static Source lockSource(Connection connection, UUID collectionId, String sourceKey) throws SQLException {
        try (var insert = connection.prepareStatement(INSERT_SOURCE)) {
            insert.setObject(1, UUID.randomUUID());
            insert.setObject(2, collectionId);
            insert.setString(3, sourceKey);
            insert.executeUpdate();
        }
        try (var query = connection.prepareStatement(LOCK_SOURCE)) {
            query.setObject(1, collectionId);
            query.setString(2, sourceKey);
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    throw new SQLException("Source row disappeared during ingest");
                }
                return new Source(row.getObject(1, UUID.class), row.getLong(2), row.getObject(3, Long.class),
                        row.getBoolean(4));
            }
        }
    }

    private static IngestResult reusableResult(Connection connection, Source source, ContentIdentity identity)
            throws SQLException {
        if (source.deleted() || source.revision() == 0) {
            return null;
        }
        var latest = readGeneration(connection, source.id(), source.revision());
        if (latest != null && latest.pending()) {
            return identity.equals(latest.identity())
                    ? new IngestResult("ACCEPTED", source.id(), source.revision(), latest.jobId()) : null;
        }
        if (source.activeGeneration() == null) {
            return null;
        }
        var active = readGeneration(connection, source.id(), source.activeGeneration());
        return active != null && identity.equals(active.identity())
                ? new IngestResult("UNCHANGED", source.id(), source.activeGeneration(), null) : null;
    }

    private static Generation readGeneration(Connection connection, UUID sourceId, long generation)
            throws SQLException {
        try (var query = connection.prepareStatement(READ_GENERATION)) {
            query.setObject(1, sourceId);
            query.setLong(2, generation);
            try (var row = query.executeQuery()) {
                return row.next() ? new Generation(new ContentIdentity(row.getString(1), row.getString(2),
                        row.getString(3)), row.getObject(4, UUID.class), row.getBoolean(5)) : null;
            }
        }
    }

    private static IngestResult createJob(Connection connection, UUID collectionId, Source source, String ref,
                                          InputSnapshot snapshot, ContentIdentity identity) throws SQLException {
        PostgresIndexWork.stopPending(connection, source.id(), source.revision(), false);
        long revision = Math.incrementExact(source.revision());
        var jobId = UUID.randomUUID();
        String taskInstance = jobId + ":1";
        try (var update = connection.prepareStatement(ADVANCE_SOURCE)) {
            update.setLong(1, revision);
            update.setObject(2, source.id());
            update.executeUpdate();
        }
        try (var insert = connection.prepareStatement(INSERT_GENERATION)) {
            insert.setObject(1, source.id());
            insert.setObject(2, collectionId);
            insert.setLong(3, revision);
            insert.setString(4, ref);
            insert.setString(5, identity.inputHash());
            insert.setLong(6, snapshot.sizeBytes());
            insert.setString(7, snapshot.originalFileName());
            insert.setString(8, identity.metadataHash());
            insert.setString(9, identity.pipelineHash());
            insert.executeUpdate();
        }
        try (var insert = connection.prepareStatement(INSERT_JOB)) {
            insert.setObject(1, jobId);
            insert.setObject(2, source.id());
            insert.setLong(3, revision);
            insert.setString(4, taskInstance);
            insert.executeUpdate();
        }
        try (var insert = connection.prepareStatement(INSERT_OUTBOX)) {
            insert.setObject(1, jobId);
            insert.setString(2, taskInstance);
            insert.executeUpdate();
        }
        return new IngestResult("ACCEPTED", source.id(), revision, jobId);
    }

    private static void insertRequest(Connection connection, String namespace, String key, String hash,
                                      IngestResult result) throws SQLException {
        try (var insert = connection.prepareStatement(INSERT_REQUEST)) {
            insert.setString(1, namespace);
            insert.setString(2, key);
            insert.setString(3, hash);
            insert.setObject(4, result.sourceId());
            insert.setLong(5, result.generation());
            if (result.jobId() == null) {
                insert.setNull(6, java.sql.Types.OTHER);
            } else {
                insert.setObject(6, result.jobId());
            }
            insert.setString(7, result.status());
            insert.executeUpdate();
        }
    }

    record Source(UUID id, long revision, Long activeGeneration, boolean deleted) {
    }

    private record ContentIdentity(String inputHash, String metadataHash, String pipelineHash) {
    }

    private record Generation(ContentIdentity identity, UUID jobId, boolean pending) {
    }

    public record IngestResult(String status, UUID sourceId, long generation, UUID jobId) {
    }

    public record Submission(IngestResult result, boolean retainedInputSnapshot) {
    }

    public record JobInfo(UUID id, UUID sourceId, String sourceKey, String collection, long generation,
                          long dispatchSeq, String status, String errorCode, String deliveryStatus, boolean active,
                          int deliveryAttempts, String lastDeliveryError, String artifactRef, String qualityReportSha256,
                          int completedChunks, int chunkCount, String stage, String queueSnapshot, int recoveries) {
    }
}
