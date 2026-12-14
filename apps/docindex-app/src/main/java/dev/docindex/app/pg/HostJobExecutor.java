package dev.docindex.app.pg;

import dev.docindex.app.*;
import dev.docindex.app.jdbc.*;

import dev.docindex.job.dbscheduler.DbSchedulerWorker.Handler;
import dev.docindex.store.postgres.PostgresIndexWork.Claim;

import java.io.IOException;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** Keep the scheduler claim alive until the borrowed executor finishes the job. */
public record HostJobExecutor(Executor executor, Handler handler) implements Handler {
    @Override
    public void execute(Claim claim) throws SQLException, IOException, InterruptedException {
        var started = new CountDownLatch(1);
        var job = new FutureTask<Void>(() -> {
            started.countDown();
            handler.execute(claim);
            return null;
        });
        try {
            executor.execute(job);
            // Bound queueing (including silent discard), not document processing time.
            if (!started.await(30, TimeUnit.SECONDS)) {
                throw new RejectedExecutionException("Host executor did not start the index job within 30s");
            }
            job.get();
        } catch (ExecutionException failure) {
            switch (failure.getCause()) {
                case SQLException sql -> throw sql;
                case IOException io -> throw io;
                case InterruptedException stop -> throw stop;
                // In particular, ClaimLost must reach db-scheduler unchanged.
                case RuntimeException problem -> throw problem;
                case Error error -> throw error;
                default -> throw new IOException("Host index job failed", failure.getCause());
            }
        } finally {
            job.cancel(true);
        }
    }
}
