package dev.docindex.app;

import dev.docindex.app.JDocIndex.JobProgress;

import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One watch, with no callback queue or permanently borrowed database connection. */
final class ProgressSubscription implements JDocIndex.Subscription {
    @FunctionalInterface
    interface Reader {
        JobProgress snapshot() throws SQLException;
    }

    private final CountDownLatch stopped = new CountDownLatch(1);
    private final CompletionStage<Void> done;

    ProgressSubscription(JobProgress initial, Duration interval, Reader read, Consumer<? super JobProgress> listener) {
        var signal = stopped;
        done = CompletableFuture.runAsync(() -> {
            try {
                observe(initial, interval, read, listener, signal);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                throw new CompletionException(stop);
            } catch (SQLException failure) {
                throw new CompletionException(failure);
            }
        }, task -> Thread.ofVirtual().name("docindex-progress").start(task)).minimalCompletionStage();
    }

    private static void observe(JobProgress current, Duration interval, Reader read,
                                Consumer<? super JobProgress> listener, CountDownLatch stopped)
            throws SQLException, InterruptedException {
        JobProgress previous = null;
        while (stopped.getCount() != 0) {
            if (!current.equals(previous)) listener.accept(current);
            if (current.terminal() || stopped.await(TimeUnit.NANOSECONDS.convert(interval), TimeUnit.NANOSECONDS)) {
                return;
            }
            previous = current;
            current = read.snapshot();
        }
    }

    @Override public CompletionStage<Void> completion() {
        return done;
    }

    @Override public void close() {
        stopped.countDown();
    }
}
