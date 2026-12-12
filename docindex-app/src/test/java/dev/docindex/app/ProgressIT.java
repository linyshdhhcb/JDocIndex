package dev.docindex.app;

import dev.docindex.app.JDocIndex.JobProgress;
import dev.docindex.store.postgres.PostgresCollections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_JDBC_URL", matches = ".+")
@ExtendWith(IsolatedIndexDatabase.class)
class ProgressIT {
    private static final Duration INTERVAL = Duration.ofMillis(100);
    @TempDir Path root;

    private JDocIndex.Config config() {
        return new JDocIndex.Config("progress-" + UUID.randomUUID(), root,
                URI.create(System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434")),
                System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_MODEL", "test-model"), JDocIndex.Options.defaults());
    }

    @Test
    void observesOtherClientsAndRespectsNamespaceAndLifecycle() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(db);
        var config = config();
        new PostgresCollections(db).create(config.namespace(), "docs", "test-model", "a".repeat(64), 3);
        try (var http = HttpClient.newHttpClient();
             var producer = JDocIndex.open(config, db, http);
             var observer = JDocIndex.open(config, db, http);
             var other = JDocIndex.open(config(), db, http)) {
            var file = Files.writeString(root.resolve("pump.txt"), "Pressure 1 bar");
            var id = producer.submit("docs", "pump", "first", file).jobId();
            assertThrows(IllegalArgumentException.class, () -> other.subscribe(id, event -> fail()));
            var events = new ArrayList<JobProgress>();
            try (var watch = observer.subscribe(id, INTERVAL, events::add)) {
                Files.writeString(file, "Pressure 2 bar");
                var next = producer.submit("docs", "pump", "second", file).jobId();
                watch.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertEquals(List.of("ACCEPTED", "SUPERSEDED"), events.stream().map(JobProgress::status).toList());

                var first = new CompletableFuture<JobProgress>();
                var stopped = observer.subscribe(next, Duration.ofHours(1), first::complete);
                assertEquals("ACCEPTED", first.get(5, TimeUnit.SECONDS).status());
                observer.close();
                stopped.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertThrows(IllegalStateException.class, () -> observer.subscribe(next, event -> fail()));
                assertEquals("ACCEPTED", producer.getJob(next).status());

                var cancelled = new ArrayList<JobProgress>();
                try (var pending = producer.subscribe(next, INTERVAL, cancelled::add)) {
                    producer.cancel(next);
                    pending.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
                }
                assertEquals(List.of("ACCEPTED", "CANCELLED"), cancelled.stream().map(JobProgress::status).toList());
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void reviewAndPublicationAreVisibleToIndependentSubscriptions() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(db);
        var config = config();
        try (var http = HttpClient.newHttpClient();
             var producer = JDocIndex.open(config, db, http);
             var observer = JDocIndex.open(config, db, http);
             var worker = JDocIndex.worker(config, db, http)) {
            producer.createCollection("docs");
            var file = Files.writeString(root.resolve("valve.txt"), "Valve 001.50 bar");
            var id = producer.submit("docs", "valve", "create", file).jobId();
            var review = new CompletableFuture<JobProgress>();
            var events = new ArrayList<JobProgress>();
            var failure = new IllegalStateException("listener failed");
            try (var bad = observer.subscribe(id, event -> { throw failure; });
                 var watch = observer.subscribe(id, INTERVAL, event -> {
                     events.add(event);
                     if ("REVIEW_REQUIRED".equals(event.status())) review.complete(event);
                 })) {
                assertSame(failure, assertThrows(ExecutionException.class,
                        () -> bad.completion().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause());
                worker.start();
                var waiting = review.get(60, TimeUnit.SECONDS);
                assertFalse(waiting.terminal());
                assertTrue(waiting.chunkCount() > 0);
                assertEquals(0, waiting.completedChunks());
                assertEquals(producer.getJob(id).qualityReportSha256(), waiting.qualityReportSha256());
                producer.review(id, waiting.qualityReportSha256(), "tester", "approve", true, null);
                watch.completion().toCompletableFuture().get(60, TimeUnit.SECONDS);
            }
            assertEquals("ACCEPTED", events.getFirst().status());
            assertTrue(events.stream().allMatch(event -> id.equals(event.jobId())));
            assertEquals(1, events.stream().filter(JobProgress::terminal).count());
            var published = events.getLast();
            assertEquals("PUBLISHED", published.status());
            assertEquals("PUBLISHED", published.stage());
            assertEquals(published.chunkCount(), published.completedChunks());
            assertTrue(published.active());
            assertTrue(producer.search("docs", "valve", 1).getFirst().content().contains("001.50"));
            var late = new ArrayList<JobProgress>();
            try (var replay = observer.subscribe(id, late::add)) {
                replay.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
            assertEquals(List.of(published), late);
        }
    }
}
