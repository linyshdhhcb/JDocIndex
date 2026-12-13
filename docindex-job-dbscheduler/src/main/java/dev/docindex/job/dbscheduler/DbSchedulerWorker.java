package dev.docindex.job.dbscheduler;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.serializer.Serializer;
import com.github.kagkarlsson.scheduler.task.Execution;
import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.ExecutionOperations;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.docindex.store.postgres.PostgresIndexWork;
import dev.docindex.store.postgres.PostgresIndexWork.Claim;
import dev.docindex.store.postgres.PostgresIndexWork.ClaimLost;
import dev.docindex.store.postgres.PostgresOutbox;
import dev.docindex.store.postgres.PostgresOutbox.Outcome;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import static dev.docindex.store.postgres.PostgresIndexWork.TASK_NAME;

/** Owns the scheduler lifecycle and translates its claims into application work. */
public final class DbSchedulerWorker implements AutoCloseable {
    private static final int MAX_ATTEMPTS = 3;
    private final Scheduler scheduler;
    private final PostgresOutbox outbox;
    private boolean closed;

    private DbSchedulerWorker(Scheduler scheduler, PostgresOutbox outbox) {
        this.scheduler = scheduler;
        this.outbox = outbox;
    }

    public static DbSchedulerWorker start(DataSource dataSource, Handler handler) {
        return start(dataSource, handler, 1);
    }

    public static DbSchedulerWorker start(DataSource dataSource, Handler handler, int parallelism) {
        if (parallelism < 1 || parallelism > 64) throw new IllegalArgumentException("Expected 1..64 workers");
        Objects.requireNonNull(handler, "handler");
        var work = new PostgresIndexWork(dataSource);
        var task = Tasks.oneTime(TASK_NAME)
                .onFailure((failed, operations) -> onFailure(work, failed, operations))
                .execute((instance, context) -> {
                    try {
                        var original = claim(context.getExecution());
                        handler.execute(original);
                        work.confirmOwnership(original);
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new WorkerFailure(failure);
                    } catch (SQLException | IOException failure) {
                        throw new WorkerFailure(failure);
                    }
                });
        String schedulerId = "docindex-" + UUID.randomUUID();
        var scheduler = Scheduler.create(dataSource, task)
                .tableName("docindex_queue.scheduled_tasks")
                .schedulerName(() -> schedulerId)
                .threads(parallelism)
                .pollUsingLockAndFetch(0.5, 1.0)
                .pollingInterval(Duration.ofSeconds(1))
                .heartbeatInterval(Duration.ofSeconds(10))
                .missedHeartbeatsLimit(6)
                .shutdownMaxWait(Duration.ofSeconds(30))
                .serializer(new EmptyTaskData())
                .build();
        scheduler.start();
        return new DbSchedulerWorker(scheduler, new PostgresOutbox(dataSource));
    }

    public synchronized Outcome dispatch(String namespace) throws SQLException {
        if (closed) {
            return Outcome.IDLE;
        }
        return outbox.dispatchNext(namespace, id ->
                scheduler.scheduleIfNotExists(new TaskInstance<Void>(TASK_NAME, id), Instant.now()));
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            scheduler.stop();
        }
    }

    private static Claim claim(Execution execution) {
        String instance = execution.getId();
        int separator = instance.indexOf(':');
        if (separator != 36) {
            throw new IllegalArgumentException("Invalid index task instance");
        }
        return new Claim(UUID.fromString(instance.substring(0, separator)), instance,
                execution.pickedBy, execution.version);
    }

    private static void onFailure(PostgresIndexWork work, ExecutionComplete failed, ExecutionOperations<Void> operations) {
        if (failed.getCause().orElse(null) instanceof ClaimLost) {
            return;
        }
        int failures = failed.getExecution().consecutiveFailures + 1;
        if (failures < MAX_ATTEMPTS) {
            operations.reschedule(failed, failed.getTimeDone().plusSeconds(1L << failures));
            return;
        }
        try {
            work.failExhausted(claim(failed.getExecution()));
        } catch (ClaimLost failure) {
            return;
        } catch (SQLException failure) {
            throw new WorkerFailure(failure);
        }
        operations.remove();
    }

    @FunctionalInterface
    public interface Handler {
        void execute(Claim claim) throws SQLException, IOException, InterruptedException;
    }

    private static final class WorkerFailure extends RuntimeException {
        private WorkerFailure(Exception cause) {
            super("Index execution failed", cause);
        }
    }

    private static final class EmptyTaskData implements Serializer {
        @Override
        public byte[] serialize(Object data) {
            if (data != null) {
                throw new IllegalArgumentException("Index tasks must have empty data");
            }
            return null;
        }

        @Override
        public <T> T deserialize(Class<T> type, byte[] data) {
            if (data != null) {
                throw new IllegalArgumentException("Index tasks must have empty data");
            }
            return null;
        }
    }
}
