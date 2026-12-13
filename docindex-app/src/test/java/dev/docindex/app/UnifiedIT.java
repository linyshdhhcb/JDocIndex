package dev.docindex.app;

import dev.docindex.rag.EmbeddingModel;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class UnifiedIT {
    @Test void originalContracts(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("store"));
        var config = new JDocIndex.Config("tenant", root, URI.create("http://localhost"), "test",
                JDocIndex.Options.defaults());
        var model = EmbeddingModel.characterNgrams(128);
        assertEquals(1, JDocIndex.migrate(db));
        assertEquals(0, JDocIndex.migrate(db));
        try (var index = JDocIndex.openWithModel(config, db, model)) {
            assertEquals(index.createCollection("docs"), index.createCollection("docs"));
            var input = Files.writeString(root.resolve("pump.txt"), "Rated pressure 1.50 bar.");
            var result = index.submit("docs", "pump", "once", input);
            assertEquals(result, index.submit("docs", "pump", "once", input));
            var id = result.jobId();
            try (var worker = JDocIndex.workerWithModel(config, db, model)) {
                worker.start();
                long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
                while (!index.getJob(id).status().equals("REVIEW_REQUIRED")) {
                    assertTrue(System.nanoTime() < deadline, index.getJob(id).toString());
                    Thread.sleep(200);
                }
            }
            var hash = index.getJob(id).qualityReportSha256();
            var decision = index.review(id, hash, "ops", "review", true, "checked");
            assertEquals(decision, index.review(id, hash, "ops", "review", true, "checked"));
            assertThrows(IllegalArgumentException.class, () -> index.review(id, hash, "ops", "review", false, "checked"));
            try (var sub = index.subscribe(id, Duration.ofMillis(100), event -> {});
                 var worker = JDocIndex.workerWithModel(config, db, model)) {
                worker.start();
                sub.completion().toCompletableFuture().get(60, TimeUnit.SECONDS);
            }
            assertTrue(index.getJob(id).active());
            assertTrue(index.search("docs", "pressure", 1).getFirst().content().contains("1.50"));
            var another = index.submit("docs", "pump", "next", input);
            assertEquals("CANCELLED", index.cancel(another.jobId()));
            assertTrue(index.getJob(id).active());
            assertEquals("DELETED", index.delete("docs", "pump", "delete").status());
            assertTrue(index.search("docs", "pressure", 1).isEmpty());
        }
    }
}
