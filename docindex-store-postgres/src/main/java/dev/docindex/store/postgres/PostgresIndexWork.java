package dev.docindex.store.postgres;

import com.pgvector.PGvector;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Business state transitions for a claimed scheduler execution. External I/O belongs to the caller. */
public final class PostgresIndexWork {
    public static final String TASK_NAME = "docindex-index";

    private static final String LOCK_SOURCE = """
            SELECT s.id, s.revision, COALESCE(s.active_generation, 0), s.deleted_at IS NOT NULL
            FROM docindex.di_source s JOIN docindex.di_job j ON j.source_id = s.id
            WHERE j.id = ? FOR UPDATE OF s
            """;
    private static final String LOCK_JOB = """
            SELECT j.generation, j.dispatch_seq, j.active_task_instance, j.active_attempt_token,
                   j.active_claim_version, j.active_picked_by, j.business_status, j.cancel_requested,
                   c.id, c.namespace, c.name, c.embedding_profile->>'modelId', c.embedding_profile->>'modelDigest',
                   c.dimensions, c.profile_hash, g.snapshot_ref, g.input_name, g.input_bytes, g.input_hash,
                   p.artifact_ref, p.manifest_hash, p.quality_hash, p.chunk_count, p.completed_chunks,
                   p.reviewable, r.actor, r.dispatch_seq, g.published_at IS NOT NULL, g.pipeline_hash,
                   (c.embedding_profile->>'maxInputTokens')::integer,
                   c.embedding_profile->>'documentTemplateVersion', c.embedding_profile->>'queryTemplateVersion',
                   (c.embedding_profile->>'profileVersion')::integer, c.embedding_profile->>'tokenizer',
                   c.embedding_profile->>'normalization', c.embedding_profile->>'provider', c.embedding_profile->>'distanceMetric'
            FROM docindex.di_job j
            JOIN docindex.di_generation g ON g.source_id = j.source_id AND g.generation = j.generation
            JOIN docindex.di_collection c ON c.id = g.collection_id
            LEFT JOIN docindex.di_checkpoint p ON p.job_id = j.id
            LEFT JOIN docindex.di_review r ON r.job_id = p.job_id AND r.quality_hash = p.quality_hash
                AND r.generation = j.generation AND r.namespace = c.namespace AND r.decision = 'APPROVE'
                AND r.dispatch_seq = j.dispatch_seq
            WHERE j.id = ? FOR UPDATE OF j
            """;
    private static final String LOCK_QUEUE = """
            SELECT 1 FROM docindex_queue.scheduled_tasks
            WHERE task_name = ? AND task_instance = ? AND picked AND picked_by = ? AND version = ?
            FOR UPDATE
            """;
    private static final String WRITE_CHUNK = """
            INSERT INTO docindex.di_chunk (collection_id, source_id, generation, ordinal, id, content,
                provenance, embedding, dimensions, profile_hash)
            VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS public.vector), ?, ?)
            """;

    private final DataSource dataSource;

    public PostgresIndexWork(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    public String cancel(String namespace, UUID jobId) throws SQLException {
        return transaction(connection -> {
            var job = locked(connection, jobId);
            if (!job.collection().namespace().equals(namespace)) {
                throw new IllegalArgumentException("Job does not exist in this namespace");
            }
            if (!job.currentRevision() || !(job.runnable() || job.status().equals("REVIEW_REQUIRED"))) {
                return job.status();
            }
            stopPending(connection, job.source().id(), job.generation(), true);
            update(connection, "UPDATE docindex.di_source SET revision = revision + 1 WHERE id = ?", job.source().id());
            return "CANCELLED";
        });
    }

    /** Caller owns the source lock. The scheduler alone removes an already delivered instance. */
    static void stopPending(Connection connection, UUID source, long generation, boolean cancel) throws SQLException {
        if (generation == 0) {
            return;
        }
        UUID id;
        try (var query = connection.prepareStatement("""
                UPDATE docindex.di_job SET business_status = ?, cancel_requested = ?, updated_at = now()
                WHERE source_id = ? AND generation = ? AND business_status IN ('ACCEPTED','RUNNING','REVIEW_REQUIRED')
                RETURNING id
                """)) {
            bind(query, cancel ? "CANCELLED" : "SUPERSEDED", cancel, source, generation);
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    return;
                }
                id = row.getObject(1, UUID.class);
            }
        }
        update(connection, """
                UPDATE docindex.di_generation SET state = 'ABANDONED'
                WHERE source_id = ? AND generation = ? AND state = 'BUILDING'
                """, source, generation);
        closePending(connection, id);
    }

    static void closePending(Connection connection, UUID id) throws SQLException {
        try (var close = connection.prepareStatement("""
                UPDATE docindex.di_outbox SET delivery_status = 'CLOSED', delivery_token = NULL, claim_until = NULL
                WHERE job_id = ? AND delivery_status = 'PENDING'
                """)) {
            bind(close, id);
            close.executeUpdate();
        }
    }

    /** Returns null for a valid queue claim whose business work is already done or superseded. */
    public Attempt begin(Claim claim) throws SQLException {
        return transaction(connection -> {
            var job = locked(connection, claim.jobId());
            lockQueue(connection, claim);
            if (!matchesDispatch(job, claim) || !job.runnable()) {
                return null;
            }
            if (matchesBoundClaim(job, claim)) {
                throw new ClaimLost();
            }
            if (!eligible(connection, job, claim.jobId())) {
                return null;
            }

            UUID token = UUID.randomUUID();
            update(connection, """
                    UPDATE docindex.di_job SET active_attempt_token = ?, active_claim_version = ?,
                        active_picked_by = ?, business_status = 'RUNNING', updated_at = now()
                    WHERE id = ?
                    """, token, claim.version(), claim.pickedBy(), claim.jobId());
            return new Attempt(claim, token, job.source().id(), job.generation(), job.collection(), job.input(),
                    job.checkpoint(), job.pipelineHash());
        });
    }

    public void prepare(Attempt attempt, String artifactRef, String manifestHash, String qualityHash,
                        int chunks, boolean reviewable) throws SQLException {
        prepare(attempt, artifactRef, manifestHash, qualityHash, chunks, reviewable, null);
    }

    public void prepare(Attempt attempt, String artifactRef, String manifestHash, String qualityHash,
                        int chunks, boolean reviewable, dev.docindex.api.ReviewPolicy automaticPolicy) throws SQLException {
        if (automaticPolicy != null && (!reviewable || automaticPolicy == dev.docindex.api.ReviewPolicy.MANUAL)) {
            throw new IllegalArgumentException("Ineligible generation for automatic approval");
        }
        transaction(connection -> {
            var job = guarded(connection, attempt);
            if (job == null) {
                return null;
            }
            if (job.checkpoint() != null) {
                throw new IllegalStateException("A frozen checkpoint already exists");
            }
            update(connection, """
                    INSERT INTO docindex.di_checkpoint
                        (job_id, artifact_ref, manifest_hash, quality_hash, chunk_count, reviewable)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, attempt.claim().jobId(), artifactRef, manifestHash, qualityHash, chunks, reviewable);
            if (automaticPolicy != null) {
                var id = attempt.claim().jobId();
                recordDecision(connection, job.collection().namespace(), id, job.generation(), job.dispatchSeq(),
                        qualityHash, "system:quality-gate", "auto:" + id, Decision.APPROVE, automaticPolicy.name());
            } else if (reviewable) {
                setStatus(connection, attempt.claim().jobId(), "REVIEW_REQUIRED", null);
            } else {
                abandon(connection, job, attempt.claim().jobId(), "FAILED", "DOCUMENT_QUALITY_FAILED");
            }
            return null;
        });
    }

    public Approval approve(String namespace, UUID jobId, String reportHash, String actor) throws SQLException {
        var result = decide(namespace, jobId, reportHash, actor, "job:" + jobId, Decision.APPROVE, null);
        return new Approval(jobId, result.dispatchSeq(), reportHash);
    }

    public enum Decision { APPROVE, REJECT }

    public record Review(UUID jobId, long generation, String qualityReportSha256, Decision decision, String actor,
                         String requestKey, String reason, Long dispatchSeq, String createdAt) {}

    public Review review(String namespace, UUID jobId) throws SQLException {
        PostgresCollections.requireName(namespace, "Namespace");
        try (var connection = dataSource.getConnection()) {
            var review = findReview(connection, namespace, jobId);
            if (review == null) {
                throw new IllegalArgumentException("No review decision in this namespace");
            }
            return review;
        }
    }

    private static Review findReview(Connection connection, String namespace, UUID jobId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT generation, quality_hash, decision, actor, request_key, reason, dispatch_seq, created_at
                FROM docindex.di_review WHERE namespace = ? AND job_id = ?
                """)) {
            bind(query, namespace, jobId);
            try (var row = query.executeQuery()) {
                return row.next() ? new Review(jobId, row.getLong(1), row.getString(2), Decision.valueOf(row.getString(3)),
                        row.getString(4), row.getString(5), row.getString(6), row.getObject(7, Long.class),
                        row.getTimestamp(8).toInstant().toString()) : null;
            }
        }
    }

    public Review decide(String namespace, UUID jobId, String reportHash, String actor, String key,
                         Decision decision, String reason) throws SQLException {
        PostgresCollections.requireName(namespace, "Namespace");
        PostgresCollections.requireName(actor, "Review actor");
        PostgresCollections.requireName(key, "Review request key");
        if (decision == null || decision == Decision.REJECT && reason == null
                || reason != null && (reason.isBlank() || reason.length() > 1024 || reason.indexOf(0) >= 0)) {
            throw new IllegalArgumentException("A rejection requires a reason of 1 to 1024 characters");
        }
        if (reportHash == null || !reportHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid quality report SHA-256");
        }
        return transaction(connection -> {
            var job = locked(connection, jobId);
            if (!job.collection().namespace().equals(namespace)) {
                throw new IllegalArgumentException("Job does not exist in this namespace");
            }
            var checkpoint = job.checkpoint();
            if (checkpoint == null || !checkpoint.qualityHash().equals(reportHash) || !checkpoint.reviewable()) {
                throw new IllegalArgumentException("Quality report does not match a reviewable generation");
            }
            var existing = findReview(connection, namespace, jobId);
            if (existing != null) {
                if (existing.decision() != decision || !existing.requestKey().equals(key)
                        || !existing.actor().equals(actor) || !Objects.equals(existing.reason(), reason)
                        || existing.generation() != job.generation() || !existing.qualityReportSha256().equals(reportHash)) {
                    throw new IllegalArgumentException("Review conflicts with an existing decision");
                }
                return existing;
            }
            if (!job.status().equals("REVIEW_REQUIRED") || !job.currentRevision()) {
                throw new IllegalArgumentException("This generation is no longer eligible for review");
            }
            recordDecision(connection, namespace, jobId, job.generation(), job.dispatchSeq(), reportHash,
                    actor, key, decision, reason);
            if (decision == Decision.REJECT) {
                abandon(connection, job, jobId, "FAILED", "REVIEW_REJECTED");
            }
            return findReview(connection, namespace, jobId);
        });
    }

    private static void recordDecision(Connection connection, String namespace, UUID jobId, long generation, long previous,
                                       String reportHash, String actor, String key, Decision decision, String reason)
            throws SQLException {
        Long dispatch = decision == Decision.APPROVE ? Math.incrementExact(previous) : null;
        try (var insert = connection.prepareStatement("""
                INSERT INTO docindex.di_review
                    (job_id, namespace, generation, quality_hash, actor, request_key, decision, reason, dispatch_seq)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (namespace, request_key) DO NOTHING
                """)) {
            bind(insert, jobId, namespace, generation, reportHash, actor, key, decision.name(), reason, dispatch);
            if (insert.executeUpdate() != 1) {
                throw new IllegalArgumentException("Review idempotency key already used in this namespace");
            }
        }
        if (decision == Decision.APPROVE) {
            String instance = jobId + ":" + dispatch;
            update(connection, """
                    UPDATE docindex.di_job SET dispatch_seq = ?, active_task_instance = ?, active_attempt_token = NULL,
                        active_claim_version = NULL, active_picked_by = NULL, business_status = 'ACCEPTED',
                        updated_at = now() WHERE id = ?
                    """, dispatch, instance, jobId);
            update(connection, """
                    INSERT INTO docindex.di_outbox (job_id, dispatch_seq, task_instance) VALUES (?, ?, ?)
                    """, jobId, dispatch, instance);
        }
    }

    /** Stores one contiguous batch and advances its durable cursor in the same transaction. */
    public boolean append(Attempt attempt, int cursor, List<IndexedChunk> batch) throws SQLException {
        var rows = List.copyOf(batch);
        if (rows.isEmpty() || rows.size() > 16) {
            throw new IllegalArgumentException("Invalid vector batch size");
        }
        int end = Math.addExact(cursor, rows.size());
        var vectors = rows.stream()
                .map(row -> PostgresCollections.vector(row.vector(), attempt.collection().dimensions())).toList();
        return transaction(connection -> {
            var job = guarded(connection, attempt);
            if (job == null) {
                return false;
            }
            var checkpoint = checkedCheckpoint(job, attempt);
            if (cursor != checkpoint.completedChunks() || end > checkpoint.chunkCount()) {
                throw new IllegalStateException("Vector batch does not match the frozen cursor");
            }
            PGvector.registerTypes(connection);
            try (var insert = connection.prepareStatement(WRITE_CHUNK)) {
                for (int offset = 0; offset < rows.size(); offset++) {
                    var row = rows.get(offset);
                    bind(insert, job.collection().id(), job.source().id(), job.generation(), cursor + offset,
                            row.id(), row.content(), row.provenanceJson(), vectors.get(offset),
                            job.collection().dimensions(), job.collection().profileHash());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            update(connection, "UPDATE docindex.di_checkpoint SET completed_chunks = ? WHERE job_id = ?",
                    end, attempt.claim().jobId());
            return true;
        });
    }

    public void rejectParserInput(Attempt attempt, dev.docindex.api.ParserInputException.Reason reason)
            throws SQLException {
        transaction(connection -> {
            var job = guarded(connection, attempt);
            if (job != null) {
                if (job.checkpoint() != null) {
                    throw new IllegalStateException("Cannot reject a frozen generation as a parser failure");
                }
                abandon(connection, job, attempt.claim().jobId(), "FAILED", reason.name());
            }
            return null;
        });
    }

    public void rejectOversizedInput(Attempt attempt) throws SQLException {
        transaction(connection -> {
            var job = guarded(connection, attempt);
            if (job != null) {
                checkedCheckpoint(job, attempt);
                abandon(connection, job, attempt.claim().jobId(), "FAILED", "EMBEDDING_INPUT_TOO_LONG");
            }
            return null;
        });
    }

    public void publish(Attempt attempt) throws SQLException {
        transaction(connection -> {
            var job = guarded(connection, attempt);
            if (job == null) {
                return null;
            }
            var checkpoint = checkedCheckpoint(job, attempt);
            if (checkpoint.completedChunks() != checkpoint.chunkCount()
                    || !hasCompleteChunks(connection, job, checkpoint.chunkCount())) {
                throw new IllegalStateException("Cannot publish an incomplete generation");
            }
            long prior = job.source().activeGeneration();
            if (prior != 0 && prior != job.generation()) {
                update(connection, """
                        UPDATE docindex.di_generation SET state = 'RETIRED', retired_at = now()
                        WHERE source_id = ? AND generation = ? AND state = 'PUBLISHED'
                        """, job.source().id(), prior);
            }
            update(connection, """
                    UPDATE docindex.di_generation SET state = 'PUBLISHED', published_at = now(), manifest_hash = ?
                    WHERE source_id = ? AND generation = ? AND state = 'BUILDING'
                    """, checkpoint.manifestHash(), job.source().id(), job.generation());
            update(connection, "UPDATE docindex.di_source SET active_generation = ? WHERE id = ?",
                    job.generation(), job.source().id());
            setStatus(connection, attempt.claim().jobId(), "PUBLISHED", null);
            return null;
        });
    }

    /** Called for the original execution before the scheduler removes an exhausted queue claim. */
    public void failExhausted(Claim claim) throws SQLException {
        transaction(connection -> {
            var job = locked(connection, claim.jobId());
            lockQueue(connection, claim);
            if (matchesDispatch(job, claim) && job.runnable() && eligible(connection, job, claim.jobId())) {
                abandon(connection, job, claim.jobId(), "FAILED", "INDEX_EXECUTION_FAILED");
            }
            return null;
        });
    }

    private static boolean hasCompleteChunks(Connection connection, Job job, int expected) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT count(*) = ? AND min(ordinal) = 0 AND max(ordinal) = ?
                FROM docindex.di_chunk WHERE source_id = ? AND generation = ?
                """)) {
            bind(query, expected, expected - 1, job.source().id(), job.generation());
            try (var rows = query.executeQuery()) {
                return rows.next() && rows.getBoolean(1);
            }
        }
    }

    private static Checkpoint checkedCheckpoint(Job job, Attempt attempt) {
        var checkpoint = job.checkpoint();
        if (checkpoint == null || !checkpoint.approved() || !checkpoint.reviewable()
                || !checkpoint.manifestHash().equals(attempt.checkpoint().manifestHash())
                || !checkpoint.qualityHash().equals(attempt.checkpoint().qualityHash())) {
            throw new IllegalStateException("A matching approved checkpoint is required");
        }
        return checkpoint;
    }

    private static Job guarded(Connection connection, Attempt attempt) throws SQLException {
        var claim = attempt.claim();
        var job = locked(connection, claim.jobId());
        lockQueue(connection, claim);
        if (!matchesDispatch(job, claim)) {
            return null;
        }
        if (!attempt.token().equals(job.token()) || !matchesBoundClaim(job, claim)) {
            throw new ClaimLost();
        }
        return job.runnable() && eligible(connection, job, claim.jobId()) ? job : null;
    }

    private static boolean eligible(Connection connection, Job job, UUID jobId) throws SQLException {
        if (job.currentRevision()) {
            return true;
        }
        abandon(connection, job, jobId, job.cancelled() || job.source().deleted() ? "CANCELLED" : "SUPERSEDED", null);
        return false;
    }

    private static void abandon(Connection connection, Job job, UUID jobId, String status, String error)
            throws SQLException {
        update(connection, """
                UPDATE docindex.di_generation SET state = 'ABANDONED'
                WHERE source_id = ? AND generation = ? AND state = 'BUILDING'
                """, job.source().id(), job.generation());
        setStatus(connection, jobId, status, error);
    }

    private static void setStatus(Connection connection, UUID jobId, String status, String error) throws SQLException {
        update(connection, """
                UPDATE docindex.di_job SET business_status = ?, error_code = ?, updated_at = now() WHERE id = ?
                """, status, error, jobId);
    }

    private static boolean matchesDispatch(Job job, Claim claim) {
        return job.taskInstance().equals(claim.instanceId());
    }

    private static boolean matchesBoundClaim(Job job, Claim claim) {
        return job.token() != null && job.claimVersion() == claim.version() && claim.pickedBy().equals(job.pickedBy());
    }

    private static Job locked(Connection connection, UUID jobId) throws SQLException {
        Source source;
        try (var query = connection.prepareStatement(LOCK_SOURCE)) {
            bind(query, jobId);
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    throw new IllegalArgumentException("Job does not exist");
                }
                source = new Source(row.getObject(1, UUID.class), row.getLong(2), row.getLong(3), row.getBoolean(4));
            }
        }
        try (var query = connection.prepareStatement(LOCK_JOB)) {
            bind(query, jobId);
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    throw new SQLException("Job disappeared under its source lock");
                }
                var collection = new PostgresCollections.CollectionProfile(row.getObject(9, UUID.class),
                        row.getString(10), row.getString(11), row.getString(12), row.getString(13),
                        row.getInt(14), row.getString(15), row.getObject(30, Integer.class));
                collection.verify(row.getString(31), row.getString(32), row.getInt(33), row.getString(34),
                        row.getString(35), row.getString(36), row.getString(37));
                var input = new StoredInput(row.getString(16), row.getString(17), row.getLong(18), row.getString(19));
                String artifact = row.getString(20);
                String reviewActor = row.getString(26);
                var checkpoint = artifact == null ? null : new Checkpoint(artifact, row.getString(21),
                        row.getString(22), row.getInt(23), row.getInt(24), row.getBoolean(25), reviewActor != null);
                return new Job(source, row.getLong(1), row.getLong(2), row.getString(3), row.getObject(4, UUID.class),
                        row.getLong(5), row.getString(6), row.getString(7), row.getBoolean(8), collection, input,
                        checkpoint, reviewActor, row.getLong(27), row.getBoolean(28), row.getString(29));
            }
        }
    }

    private static void lockQueue(Connection connection, Claim claim) throws SQLException {
        try (var query = connection.prepareStatement(LOCK_QUEUE)) {
            bind(query, TASK_NAME, claim.instanceId(), claim.pickedBy(), claim.version());
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    throw new ClaimLost();
                }
            }
        }
    }

    <T> T transaction(Transaction<T> action) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            connection.setAutoCommit(false);
            try {
                T result = action.apply(connection);
                connection.commit();
                return result;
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

    static void update(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Expected to update one index lifecycle row");
            }
        }
    }

    static void bind(PreparedStatement statement, Object... args) throws SQLException {
        for (int index = 0; index < args.length; index++) {
            statement.setObject(index + 1, args[index]);
        }
    }

    @FunctionalInterface
    interface Transaction<T> {
        T apply(Connection connection) throws SQLException;
    }

    private record Source(UUID id, long revision, long activeGeneration, boolean deleted) {
    }

    private record Job(Source source, long generation, long dispatchSeq, String taskInstance, UUID token,
                       long claimVersion, String pickedBy, String status, boolean cancelled,
                       PostgresCollections.CollectionProfile collection, StoredInput input,
                       Checkpoint checkpoint, String reviewActor, long reviewDispatch, boolean published,
                       String pipelineHash) {
        boolean runnable() {
            return !published && ("ACCEPTED".equals(status) || "RUNNING".equals(status));
        }

        boolean currentRevision() {
            return !source.deleted() && !cancelled && source.revision() == generation;
        }
    }

    public record Claim(UUID jobId, String instanceId, String pickedBy, long version) {
        public Claim {
            Objects.requireNonNull(jobId, "jobId");
            Objects.requireNonNull(instanceId, "instanceId");
            Objects.requireNonNull(pickedBy, "pickedBy");
        }
    }

    public record Attempt(Claim claim, UUID token, UUID sourceId, long generation,
                          PostgresCollections.CollectionProfile collection, StoredInput input, Checkpoint checkpoint,
                          String pipelineHash) {
        public boolean matchesPipeline(String version) {
            return pipelineHash.equals(PostgresHashes.hash(version, collection.profileHash()));
        }
    }

    public record StoredInput(String reference, String name, long bytes, String hash) {
    }

    public record Checkpoint(String artifactRef, String manifestHash, String qualityHash, int chunkCount,
                             int completedChunks, boolean reviewable, boolean approved) {
    }

    public record IndexedChunk(String id, String content, String provenanceJson, List<Float> vector) {
    }

    public record Approval(UUID jobId, long dispatchSeq, String qualityReportSha256) {
    }

    public static final class ClaimLost extends RuntimeException {
        public ClaimLost() {
            super("Scheduler claim no longer belongs to this execution");
        }
    }
}
