package dev.docindex.app;

import dev.docindex.app.jdbc.*;


import dev.docindex.rag.EmbeddingModel;
import dev.docindex.task.TaskStore;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StandaloneSdkTest {
    @Test void providerAndLegacySdkShareTheSameQueue(@TempDir Path root) throws Exception {
        for (String name : new String[]{"org.postgresql.Driver", "org.flywaydb.core.Flyway",
                "dev.docindex.store.postgres.PostgresOutbox", "dev.docindex.app.pg.PostgresTasks",
                "dev.docindex.job.dbscheduler.DbSchedulerWorker"}) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(name));
        }
        var db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        var model = EmbeddingModel.characterNgrams(512);
        var config = new JDocIndex.Config("standalone", root, URI.create("http://localhost"),
                "char-bigram-v1", JDocIndex.Options.defaults());
        try (var sdk = JDocIndex.openWithModel(config, db, model)) {
            var backend = TaskBackend.resolve(db);
            assertEquals(1, backend.migrate(db));
            assertEquals(0, JDocIndex.migrate(db));
            TaskStore store = backend.open(db, new TaskBackend.Context(config,
                    JobEmbeddings.fixed("custom", config.model(), model), null));
            var profile = store.create("docs");
            assertEquals(profile.id(), sdk.createCollection("docs").id());
            var file = Files.writeString(root.resolve("input.txt"), "Portable task input");
            var id = store.submit("docs", "first", "create", "input.txt", () -> Files.newInputStream(file)).jobId();
            assertEquals(id, sdk.getJob(id).id());
            assertTrue(store.decision(id).isEmpty());
            assertNull(sdk.decision(id));
            assertEquals("CANCELLED", sdk.cancel(id));
            assertEquals("CANCELLED", store.info(id).status());
        } finally {
            db.dispose();
        }
    }
}
