package dev.docindex.lucene;

import dev.docindex.app.JDocIndex;
import dev.docindex.rag.EmbeddingModel;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TaskProjectionTest {
    @Test void publishedRevisionsInvalidateTheSnapshot(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:file:" + root.resolve("jobs"), "sa", "");
        var config = new JDocIndex.Config("site", root.resolve("data"), URI.create("http://localhost"),
                "test", JDocIndex.Options.defaults());
        var model = EmbeddingModel.characterNgrams(128);
        try (var index = JDocIndex.openWithModel(config, db, model);
             var worker = JDocIndex.workerWithModel(config, db, model)) {
            JDocIndex.migrate(db);
            index.createCollection("docs");
            worker.start();
            var file = root.resolve("spec.txt");
            var first = index.submit("docs", "pump", "first", Files.writeString(file, "Pressure 5 bar.")).jobId();
            approve(index, first);
            var auto = root.resolve("automatic");
            try (var client = JDocIndex.openWithModel(config, db, model)) {
                client.enableProjections(auto);
                assertEquals(1, client.search("docs", "pressure", 1).size());
                try (var files = Files.walk(auto)) {
                    assertTrue(files.anyMatch(p -> p.getFileName().toString().startsWith("segments_")));
                }
            }
            var path = root.resolve("snapshot");
            try (var snapshot = LiveLuceneIndex.tasks(db, "site", "docs", path)) {
                index.projection("docs", snapshot);
                var token = index.jobKeys("docs").issue("site", "docs",
                        new dev.docindex.rag.jdbc.JdbcRagKeys.Policy(java.util.Set.of(
                                dev.docindex.rag.jdbc.JdbcRagIndex.Action.JOB_QUERY,
                                dev.docindex.rag.jdbc.JdbcRagIndex.Action.JOB_SEARCH), java.util.Map.of()),
                        java.time.Instant.now().plusSeconds(90));
                try (var reader = index.authorized("docs", token.token())) {
                    assertEquals(1, reader.search("docs", "pressure", 1).getFirst().generation());
                }
                awaitProjection(snapshot, 1);
                var second = index.submit("docs", "pump", "second", Files.writeString(file, "Pressure 9 bar.")).jobId();
                await(index, second, "REVIEW_REQUIRED");
                assertTrue(index.search("docs", "pressure", 1).getFirst().content().contains("5 bar"));
                assertEquals(1, snapshot.indexedChunks());
                approve(index, second);
                var updated = index.search("docs", "pressure", 1).getFirst();
                assertEquals(2, updated.generation());
                assertTrue(updated.content().contains("9 bar"));
                awaitProjection(snapshot, 2);
                var extra = index.submit("docs", "fan", "extra", Files.writeString(file, "Airflow velocity.")).jobId();
                approve(index, extra);
                assertEquals("fan", index.search("docs", "Airflow velocity.", 1).getFirst().sourceKey());
                awaitProjection(snapshot, 3);
                try (var reopened = LiveLuceneIndex.tasks(db, "site", "docs", path)) {
                    reopened.refresh();
                    assertEquals(0, reopened.indexedChunks());
                    assertEquals(snapshot.generation(), reopened.generation());
                }
                index.delete("docs", "fan", "remove-extra");
                index.delete("docs", "pump", "delete");
                assertTrue(index.search("docs", "pressure", 1).isEmpty());
                assertEquals(3, snapshot.indexedChunks());
            }
        } finally {
            db.dispose();
        }
    }

    private static void awaitProjection(LiveLuceneIndex index, long count) throws Exception {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (index.indexedChunks() != count && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(count, index.indexedChunks());
    }

    private static void approve(JDocIndex.DocumentIndexer index, UUID id) throws Exception {
        await(index, id, "REVIEW_REQUIRED");
        index.review(id, index.getJob(id).qualityReportSha256(), "ops", id.toString(), true, "checked");
        await(index, id, "PUBLISHED");
    }

    private static void await(JDocIndex.DocumentIndexer index, UUID id, String state) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!index.getJob(id).status().equals(state)) {
            assertTrue(System.nanoTime() < deadline, index.getJob(id).toString());
            Thread.sleep(100);
        }
    }
}
