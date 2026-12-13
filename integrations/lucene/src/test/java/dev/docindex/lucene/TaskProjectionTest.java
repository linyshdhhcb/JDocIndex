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
            var path = root.resolve("snapshot");
            LuceneProjection.buildTasks(db, "site", "docs", path);
            try (var snapshot = new LuceneProjection(path)) {
                index.projection("docs", snapshot);
                assertEquals(1, index.search("docs", "pressure", 1).getFirst().generation());
                var second = index.submit("docs", "pump", "second", Files.writeString(file, "Pressure 9 bar.")).jobId();
                await(index, second, "REVIEW_REQUIRED");
                assertTrue(index.search("docs", "pressure", 1).getFirst().content().contains("5 bar"));
                approve(index, second);
                var updated = index.search("docs", "pressure", 1).getFirst();
                assertEquals(2, updated.generation());
                assertTrue(updated.content().contains("9 bar"));
                var extra = index.submit("docs", "fan", "extra", Files.writeString(file, "Airflow velocity.")).jobId();
                approve(index, extra);
                assertEquals("fan", index.search("docs", "Airflow velocity.", 1).getFirst().sourceKey());
                index.delete("docs", "fan", "remove-extra");
                index.delete("docs", "pump", "delete");
                assertTrue(index.search("docs", "pressure", 1).isEmpty());
            }
        } finally {
            db.dispose();
        }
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
