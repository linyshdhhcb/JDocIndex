package dev.docindex.store.postgres;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/** Leases a durable dispatch, invokes the scheduler outside the lease transaction and records the outcome. */
public final class PostgresOutbox {
    private static final String CLAIM = """
            WITH due AS (
                SELECT o.job_id, o.dispatch_seq
                FROM docindex.di_outbox o
                JOIN docindex.di_job j ON j.id = o.job_id
                JOIN docindex.di_source s ON s.id = j.source_id
                JOIN docindex.di_collection c ON c.id = s.collection_id
                WHERE c.namespace = ? AND o.delivery_status = 'PENDING'
                    AND o.next_attempt_at <= clock_timestamp()
                    AND (o.claim_until IS NULL OR o.claim_until <= clock_timestamp())
                ORDER BY o.next_attempt_at, o.job_id, o.dispatch_seq
                LIMIT 1 FOR UPDATE OF o SKIP LOCKED
            )
            UPDATE docindex.di_outbox o
            SET delivery_token = ?, claim_until = clock_timestamp() + interval '30 seconds', attempts = attempts + 1
            FROM due WHERE o.job_id = due.job_id AND o.dispatch_seq = due.dispatch_seq
            RETURNING o.job_id, o.dispatch_seq, o.task_instance, o.attempts
            """;
    private static final String CURRENT = """
            SELECT 1 FROM docindex.di_job
            WHERE id = ? AND dispatch_seq = ? AND active_task_instance = ?
                AND business_status IN ('ACCEPTED', 'RUNNING')
            """;
    private static final String FINISH = """
            UPDATE docindex.di_outbox SET delivery_status = ?, delivery_token = NULL, claim_until = NULL,
                last_error = NULL
            WHERE job_id = ? AND dispatch_seq = ? AND delivery_status = 'PENDING' AND delivery_token = ?
            """;
    private static final String RETRY = """
            UPDATE docindex.di_outbox SET delivery_token = NULL, claim_until = NULL,
                last_error = 'SCHEDULER_DELIVERY_FAILED',
                next_attempt_at = clock_timestamp() + make_interval(secs => ?)
            WHERE job_id = ? AND dispatch_seq = ? AND delivery_status = 'PENDING' AND delivery_token = ?
            """;

    private final DataSource dataSource;

    public PostgresOutbox(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    /** The callback must schedule the given task instance if absent and accept an existing instance as success. */
    public Outcome dispatchNext(String namespace, Consumer<String> scheduleIfAbsent) throws SQLException {
        PostgresCollections.requireName(namespace, "Namespace");
        Objects.requireNonNull(scheduleIfAbsent, "scheduleIfAbsent");
        var claim = claimNext(namespace);
        if (claim == null) {
            return Outcome.IDLE;
        }
        if (!isCurrent(claim)) {
            return finish(claim, Outcome.CLOSED);
        }
        try {
            scheduleIfAbsent.accept(claim.taskInstance());
        } catch (RuntimeException failure) {
            return retry(claim);
        }
        return finish(claim, Outcome.DELIVERED);
    }

    private Lease claimNext(String namespace) throws SQLException {
        UUID token = UUID.randomUUID();
        try (var db = dataSource.getConnection(); var statement = db.prepareStatement(CLAIM)) {
            if (!db.getAutoCommit()) {
                throw new SQLException("Outbox requires autocommit on newly borrowed connections");
            }
            statement.setString(1, namespace);
            statement.setObject(2, token);
            try (var row = statement.executeQuery()) {
                return row.next() ? new Lease(row.getObject(1, UUID.class), row.getLong(2), row.getString(3),
                        row.getInt(4), token) : null;
            }
        }
    }

    private boolean isCurrent(Lease claim) throws SQLException {
        try (var db = dataSource.getConnection(); var query = db.prepareStatement(CURRENT)) {
            query.setObject(1, claim.jobId());
            query.setLong(2, claim.dispatchSeq());
            query.setString(3, claim.taskInstance());
            try (var row = query.executeQuery()) {
                return row.next();
            }
        }
    }

    private Outcome finish(Lease claim, Outcome outcome) throws SQLException {
        try (var db = dataSource.getConnection(); var statement = db.prepareStatement(FINISH)) {
            statement.setString(1, outcome.name());
            statement.setObject(2, claim.jobId());
            statement.setLong(3, claim.dispatchSeq());
            statement.setObject(4, claim.token());
            return statement.executeUpdate() == 1 ? outcome : Outcome.CLAIM_LOST;
        }
    }

    private Outcome retry(Lease claim) throws SQLException {
        if (claim.attempts() >= 5) {
            return new PostgresIndexWork(dataSource).finishExhaustedDelivery(
                    claim.jobId(), claim.dispatchSeq(), claim.token());
        }
        try (var db = dataSource.getConnection(); var statement = db.prepareStatement(RETRY)) {
            statement.setDouble(1, 1 << Math.min(8, claim.attempts()));
            statement.setObject(2, claim.jobId());
            statement.setLong(3, claim.dispatchSeq());
            statement.setObject(4, claim.token());
            return statement.executeUpdate() == 1 ? Outcome.RETRY_PENDING : Outcome.CLAIM_LOST;
        }
    }

    private record Lease(UUID jobId, long dispatchSeq, String taskInstance, int attempts, UUID token) {
    }

    public enum Outcome {
        IDLE, DELIVERED, CLOSED, RETRY_PENDING, CLAIM_LOST, EXHAUSTED
    }
}
