package dev.docindex.app;

import dev.docindex.app.pg.*;


import dev.docindex.store.postgres.PostgresIndexWork.Claim;
import dev.docindex.store.postgres.PostgresIndexWork.ClaimLost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class HostJobExecutorTest {
    private final Claim claim = new Claim(UUID.randomUUID(), "instance", "worker", 1);

    @Test void preservesFailureTypesAndClaimLossForScheduler() {
        var lost = new ClaimLost();
        var sql = new SQLException();
        var io = new IOException();
        var stop = new InterruptedException();
        try (var pool = Executors.newSingleThreadExecutor()) {
            assertSame(lost, assertThrows(ClaimLost.class,
                    () -> new HostJobExecutor(pool, c -> { throw lost; }).execute(claim)));
            assertSame(sql, assertThrows(SQLException.class,
                    () -> new HostJobExecutor(pool, c -> { throw sql; }).execute(claim)));
            assertSame(io, assertThrows(IOException.class,
                    () -> new HostJobExecutor(pool, c -> { throw io; }).execute(claim)));
            assertSame(stop, assertThrows(InterruptedException.class,
                    () -> new HostJobExecutor(pool, c -> { throw stop; }).execute(claim)));
        }
    }

    @Test void rejectionDoesNotRunTheJobInline() {
        var executed = new AtomicBoolean();
        var jobs = new HostJobExecutor(task -> { throw new RejectedExecutionException(); }, c -> executed.set(true));
        assertThrows(RejectedExecutionException.class, () -> jobs.execute(claim));
        assertFalse(executed.get());
    }

    @Test void interruptBeforeStartPreventsLateExecution() throws Exception {
        var queue = new LinkedBlockingQueue<Runnable>();
        var executed = new AtomicBoolean();
        var jobs = new HostJobExecutor(queue::add, c -> executed.set(true));
        var waiting = new FutureTask<>(() -> assertThrows(InterruptedException.class, () -> jobs.execute(claim)));
        var thread = Thread.startVirtualThread(waiting);
        var pending = queue.take();
        thread.interrupt();
        waiting.get(5, TimeUnit.SECONDS);
        pending.run();
        assertFalse(executed.get());
    }

    @Test void interruptDuringWorkStopsOnlyThisJob() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var jobs = new HostJobExecutor(pool, c -> {
                started.countDown();
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException stop) {
                    interrupted.countDown();
                    throw stop;
                }
            });
            var waiting = new FutureTask<>(() -> assertThrows(InterruptedException.class, () -> jobs.execute(claim)));
            var thread = Thread.startVirtualThread(waiting);
            assertTrue(started.await(3, TimeUnit.SECONDS));
            thread.interrupt();
            waiting.get(3, TimeUnit.SECONDS);
            assertTrue(interrupted.await(3, TimeUnit.SECONDS));
            assertTrue(pool.submit(() -> true).get(3, TimeUnit.SECONDS));
        }
    }
}
