package dev.docindex.app;

import dev.docindex.app.JDocIndex.JobProgress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ProgressSubscriptionTest {
    private static final Duration INTERVAL = Duration.ofMillis(1);
    private final UUID id = UUID.randomUUID();

    private JobProgress progress(String status, String stage, int completed) {
        return new JobProgress(id, 1, 2, status, stage, completed, 48,
                status.equals("FAILED") ? "EMBEDDING_FAILED" : null, null, status.equals("PUBLISHED"));
    }

    @Test void reportsStageAndBatchChangesOnceThenStopsAtFailure() throws Exception {
        var initial = progress("RUNNING", "APPROVED", 0);
        var embedding = progress("RUNNING", "EMBEDDING", 0);
        var batch = progress("RUNNING", "EMBEDDING", 16);
        var failed = progress("FAILED", "EMBEDDING", 16);
        var reads = List.of(initial, embedding, batch, progress("RUNNING", "EMBEDDING", 16), failed).iterator();
        var events = new ArrayList<JobProgress>();
        try (var watch = new ProgressSubscription(initial, INTERVAL, reads::next, event -> {
            assertTrue(Thread.currentThread().isVirtual());
            events.add(event);
        })) {
            watch.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        assertEquals(List.of(initial, embedding, batch, failed), events);
        assertEquals("EMBEDDING_FAILED", events.getLast().errorCode());
    }

    @Test void queryFailureIsNotReportedAsAnIndexFailure() {
        var error = new SQLException("connection lost");
        var events = new ArrayList<JobProgress>();
        var initial = progress("RUNNING", "EMBEDDING", 16);
        try (var watch = new ProgressSubscription(initial, INTERVAL, () -> { throw error; }, events::add)) {
            var completion = watch.completion().toCompletableFuture();
            assertSame(error, assertThrows(ExecutionException.class,
                    () -> completion.get(5, TimeUnit.SECONDS)).getCause());
        }
        assertEquals(List.of(initial), events);
    }

    @Test void closingDuringReadDiscardsLateResultsAndDoesNotInterruptHostCode() throws Exception {
        var reading = new CompletableFuture<Void>();
        var release = new CompletableFuture<JobProgress>();
        var events = new ArrayList<JobProgress>();
        var initial = progress("RUNNING", "EMBEDDING", 32);
        var watch = new ProgressSubscription(initial, INTERVAL, () -> {
            reading.complete(null);
            return release.orTimeout(5, TimeUnit.SECONDS).join();
        }, events::add);
        reading.get(5, TimeUnit.SECONDS);
        watch.close();
        watch.close();
        release.complete(progress("PUBLISHED", "PUBLISHED", 48));
        watch.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(List.of(initial), events);
    }

    @Test void invalidSubscriptionsAreRejectedBeforeOpeningConnections(@TempDir Path root) throws Exception {
        var config = new JDocIndex.Config("test", root, URI.create("http://127.0.0.1:1"), "offline",
                JDocIndex.Options.defaults());
        try (var http = HttpClient.newHttpClient();
             var index = JDocIndex.open(config, new PGSimpleDataSource(), http)) {
            assertThrows(NullPointerException.class, () -> index.subscribe(null, event -> fail()));
            assertThrows(NullPointerException.class, () -> index.subscribe(id, null));
            assertThrows(IllegalArgumentException.class, () -> index.subscribe(id, Duration.ZERO, event -> fail()));
            assertThrows(IllegalArgumentException.class, () -> index.subscribe(id, Duration.ofNanos(1), event -> fail()));
        }
    }
}
