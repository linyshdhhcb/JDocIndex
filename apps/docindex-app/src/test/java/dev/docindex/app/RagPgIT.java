package dev.docindex.app;

import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.cli.IndexCommands;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.VectorStore;
import dev.docindex.vector.pgvector.PgVectors;
import dev.docindex.rag.adapters.RagIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(IsolatedIndexDatabase.class)
@EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_JDBC_URL", matches = ".+")
class RagPgIT {
    private static int cliStatus(org.postgresql.ds.PGSimpleDataSource db, String ns, Path dir, java.util.UUID job) throws Exception {
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                "dev.docindex.cli.DocIndexMain", "job", "get", job.toString());
        var env = command.environment();
        env.put("DOCINDEX_NAMESPACE", ns);
        env.put("DOCINDEX_DATA_DIR", dir.toString());
        env.put("DOCINDEX_JDBC_URL", db.getURL());
        env.put("DOCINDEX_JDBC_USER", db.getUser());
        env.put("DOCINDEX_JDBC_PASSWORD", db.getPassword());
        var process = command.redirectErrorStream(true).redirectOutput(dir.resolve("cli.log").toFile()).start();
        try {
            assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
            var output = java.nio.file.Files.readString(dir.resolve("cli.log"));
            assertTrue(output.contains(process.exitValue() == 75 ? "COLLECTION_LIMIT" : job.toString()),
                    "CLI exit " + process.exitValue());
            return process.exitValue();
        } finally { process.destroyForcibly(); }
    }

    @Test void governanceHealth() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(db);
        assertTrue(dev.docindex.app.pg.PostgresDatabase.inspect(db).ready());
        try (var c = db.getConnection(); var s = c.createStatement()) {
            s.execute("ALTER TABLE jdi_budget_v1 RENAME TO hidden_budget");
            try { assertFalse(dev.docindex.app.pg.PostgresDatabase.inspect(db).ready()); }
            finally { s.execute("ALTER TABLE hidden_budget RENAME TO jdi_budget_v1"); }
        }
    }

    @Test void unchangedRowsSurviveRevision(@TempDir Path dir) throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        JdbcRagIndex.install(db);
        var model = EmbeddingModel.characterNgrams(64);
        var split = Splitters.recursive(4);
        var catalog = new JdbcRagIndex(db, "delta", "test", model, (t,c,s,a) -> true);
        var reader = new JdbcRagIndex(db, "delta", "test", model, (t,c,s,a) -> true);
        catalog.put("unchanged-rows", 1, "aaaabbbbcccc", split);
        assertEquals(3, reader.search("aaaa", 3).size());
        try (var connection = db.getConnection(); var statement = connection.prepareStatement("""
                SELECT v.xmin::text FROM jdi_chunk_v1 v JOIN jdi_source_v1 d USING(scope_id,source_id)
                WHERE d.source_key='unchanged-rows' ORDER BY v.ordinal_no
                """)) {
            String original;
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                original = rows.getString(1);
            }
            catalog.put("unchanged-rows", 2, "aaaaddddcccc", split);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(original, rows.getString(1));
                assertTrue(rows.next());
                assertNotEquals(original, rows.getString(1));
                assertTrue(rows.next());
                assertEquals(original, rows.getString(1));
                assertFalse(rows.next());
            }
            assertEquals(2, reader.search("dddd", 1).getFirst().passage().revision());
        }
        try (var index = RagIndex.open(dir, "delta", model, (name, dim) -> new PgVectors(db, name, dim))) {
            index.put("moved", 1, "aaaabbbbcccc", split);
            var key = index.nearest("aaaa", 1).getFirst().passage().id();
            try (var c = db.getConnection(); var s = c.prepareStatement("SELECT xmin::text FROM public."
                    + VectorStore.collectionName(index.collection()) + " WHERE id=?")) {
                s.setObject(1, key);
                String original;
                try (var rows = s.executeQuery()) {
                    assertTrue(rows.next());
                    original = rows.getString(1);
                }
                index.put("moved", 2, "ccccddddaaaa", split);
                try (var rows = s.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals(original, rows.getString(1));
                }
                assertEquals(8, index.nearest("aaaa", 1).getFirst().passage().span().start());
                assertEquals(new RagIndex.Audit(3, 0, 0), index.reconcile(false));
            }
        }
    }

    @Test void syncCommittedH2Revisions(@TempDir Path root) throws Exception {
        var pg = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(pg);
        var h2 = new org.h2.jdbcx.JdbcDataSource();
        h2.setURL("jdbc:h2:file:" + root.resolve("original"));
        JDocIndex.migrate(h2);
        var model = EmbeddingModel.characterNgrams(128);
        var old = new JDocIndex.Config("returning", root.resolve("original-data"), java.net.URI.create("http://localhost"),
                "offline", JDocIndex.Options.defaults());
        var next = new JDocIndex.Config(old.namespace(), root.resolve("mirror"), old.ollama(), old.model(), old.options());
        var file = root.resolve("pump.txt");
        try (var source = JDocIndex.openWithModel(old, h2, model);
             var target = JDocIndex.openWithModel(next, pg, model)) {
            source.createCollection("docs");
            target.createCollection("docs");
            source.jobKeys("docs").configureQuota(old.namespace(), "docs", 4, 0);
            for (int revision = 1; revision <= 2; revision++) {
                java.nio.file.Files.writeString(file, "Pressure " + revision + " bar");
                var accepted = source.submit("docs", "pump", "put-" + revision, file);
                var id = accepted.jobId();
                try (var worker = JDocIndex.workerWithModel(old, h2, model)) {
                    worker.start();
                    waitFor(source, id, "REVIEW_REQUIRED");
                    assertThrows(java.io.IOException.class, () -> JDocIndex.syncH2(h2, old.directory(), pg, next, "docs"));
                    if (revision == 2) assertTrue(target.search("docs", "pressure", 1).getFirst().content().contains("1 bar"));
                    source.review(id, source.getJob(id).qualityReportSha256(), "admin", "approve-" + revision, true, "ok");
                    waitFor(source, id, "PUBLISHED");
                }
                if (revision == 2) {
                    target.jobKeys("docs").configureQuota(old.namespace(), "docs", 3, 0);
                    assertThrows(java.sql.SQLException.class, () -> JDocIndex.syncH2(h2, old.directory(), pg, next, "docs"));
                    assertTrue(target.search("docs", "pressure", 1).getFirst().content().contains("1 bar"));
                    target.jobKeys("docs").configureQuota(old.namespace(), "docs", 4, 0);
                }
                assertEquals(1, JDocIndex.syncH2(h2, old.directory(), pg, next, "docs"));
                assertEquals(0, JDocIndex.syncH2(h2, old.directory(), pg, next, "docs"));
                assertTrue(target.getJob(id).active());
                assertEquals(id, target.submit("docs", "pump", "put-" + revision, file).jobId());
                assertTrue(target.search("docs", "pressure", 1).getFirst().content().contains(revision + " bar"));
            }
            var rollback = new org.h2.jdbcx.JdbcDataSource();
            rollback.setURL("jdbc:h2:file:" + root.resolve("rollback"));
            JDocIndex.migrate(rollback);
            var restored = new JDocIndex.Config(old.namespace(), root.resolve("rollback-data"), old.ollama(),
                    old.model(), old.options());
            assertEquals(2, JDocIndex.importPostgres(pg, next.directory(), rollback, restored, model, "docs"));
            try (var restoredIndex = JDocIndex.openWithModel(restored, rollback, model)) {
                assertTrue(restoredIndex.search("docs", "pressure", 1).getFirst().content().contains("2 bar"));
                assertEquals(source.submit("docs", "pump", "put-2", file).jobId(),
                        restoredIndex.submit("docs", "pump", "put-2", file).jobId());
            }
            assertEquals(2, H2Archive.backup(rollback, restored.directory(), root.resolve("archive")).generations());
            var removed = source.delete("docs", "pump", "delete-3");
            assertEquals(1, JDocIndex.syncH2(h2, old.directory(), pg, next, "docs"));
            assertTrue(target.search("docs", "pressure", 1).isEmpty());
            assertEquals(removed, target.delete("docs", "pump", "delete-3"));
            target.submit("docs", "pump", "diverge", file);
            assertThrows(java.io.IOException.class, () -> JDocIndex.syncH2(h2, old.directory(), pg, next, "docs"));
            assertTrue(source.search("docs", "pressure", 1).isEmpty());
        }
    }

    @Test void migrateFrozenReviewAndPublishedHead(@TempDir Path root) throws Exception {
        var pg = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(pg);
        var h2 = new org.h2.jdbcx.JdbcDataSource();
        h2.setURL("jdbc:h2:file:" + root.resolve("newdb"));
        JDocIndex.migrate(h2);
        var model = EmbeddingModel.characterNgrams(128);
        var old = new JDocIndex.Config("transfer", root.resolve("old"), java.net.URI.create("http://localhost"),
                "offline", JDocIndex.Options.defaults());
        var next = new JDocIndex.Config("transfer", root.resolve("new"), old.ollama(), old.model(), old.options());
        var file = java.nio.file.Files.writeString(root.resolve("doc.txt"), "Pressure 12 bar");
        try (var source = JDocIndex.openWithModel(old, pg, model);
             var target = JDocIndex.openWithModel(next, h2, model)) {
            source.createCollection("docs");
            source.jobKeys("docs").configureQuota("transfer", "docs", 1, 0);
            var first = source.submit("docs", "paper", "first", file);
            var id = first.jobId();
            java.util.UUID pending;
            try (var worker = JDocIndex.workerWithModel(old, pg, model)) {
                worker.start();
                waitFor(source, id, "REVIEW_REQUIRED");
                source.review(id, source.getJob(id).qualityReportSha256(), "reviewer", "a", true, "checked");
                waitFor(source, id, "PUBLISHED");
                java.nio.file.Files.writeString(file, "Pressure 24 bar");
                pending = source.submit("docs", "paper", "second", file).jobId();
                waitFor(source, pending, "REVIEW_REQUIRED");
            }
            var deleted = source.delete("docs", "obsolete", "remove");
            var failed = new JDocIndex.Config("transfer", root.resolve("damaged"), old.ollama(), old.model(), old.options());
            try (var paths = java.nio.file.Files.walk(old.directory().resolve("snapshots"))) {
                var snapshot = paths.filter(java.nio.file.Files::isRegularFile).findFirst().orElseThrow();
                var copy = failed.directory().resolve(old.directory().relativize(snapshot));
                java.nio.file.Files.createDirectories(copy.getParent());
                java.nio.file.Files.writeString(copy, "corrupted");
                assertThrows(java.io.IOException.class,
                        () -> JDocIndex.importPostgres(pg, old.directory(), h2, failed, model, "docs"));
                assertThrows(IllegalArgumentException.class, () -> target.getJob(id));
            }
            assertEquals(2, JDocIndex.importPostgres(pg, old.directory(), h2, next, model, "docs"));
            assertThrows(java.io.IOException.class,
                    () -> JDocIndex.importPostgres(pg, old.directory(), h2, next, model, "docs"));
            try (var held = JdbcRagKeys.reserveHost(h2, "transfer", "docs", 0, 0)) {
                assertNotNull(held);
                assertThrows(JDocIndex.CollectionLimit.class, () -> target.getJob(id));
            }
            assertEquals(deleted, target.delete("docs", "obsolete", "remove"));
            assertEquals(first.sourceId(), target.getJob(id).sourceId());
            assertEquals(pending, target.submit("docs", "paper", "second", file).jobId());
            assertTrue(target.search("docs", "pressure", 1).getFirst().content().contains("12"));
            var evidence = target.search("docs", "pressure", 1).getFirst();
            assertEquals(source.search("docs", "pressure", 1).getFirst().provenanceJson(), evidence.provenanceJson());
            var hash = source.getJob(pending).qualityReportSha256();
            target.review(pending, hash, "reviewer", "b", true, "ok");
            try (var worker = JDocIndex.workerWithModel(next, h2, model)) {
                worker.start();
                waitFor(target, pending, "PUBLISHED");
            }
            assertTrue(target.search("docs", "pressure", 1).getFirst().content().contains("24"));
            assertTrue(source.getJob(id).active());
            assertFalse(target.getJob(id).active());
        }
    }

    private static void waitFor(JDocIndex.DocumentIndexer index, java.util.UUID id, String status) throws Exception {
        for (int i = 0; i < 240; i++) {
            if (status.equals(index.getJob(id).status())) return;
            Thread.sleep(250);
        }
        assertEquals(status, index.getJob(id).status());
    }

    @Test void publishedJobWithoutOllamaAndProfileIsolation(@TempDir Path dir) throws Exception {
        var db = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(db);
        var config = new JDocIndex.Config("custom-" + java.util.UUID.randomUUID(), dir,
                java.net.URI.create("http://127.0.0.1:1"), "offline",
                new JDocIndex.Options(2048, dev.docindex.api.ReviewPolicy.ALLOW_UNPAGED, null, "eng", false));
        var model = EmbeddingModel.characterNgrams(128);
        try (var index = JDocIndex.openWithModel(config, db, model);
             var worker = JDocIndex.workerWithModel(config, db, model)) {
            var profile = index.createCollection("docs");
            assertTrue(profile.usesProvider("custom"));
            assertFalse(profile.usesProvider("ollama"));
            UnifiedIT.lostLease(db, index, config.namespace());
            var file = java.nio.file.Files.writeString(dir.resolve("doc.txt"), "Index storage 001.50 bar");
            var job = index.submit("docs", "manual", "first", file).jobId();
            worker.start();
            for (int i = 0; i < 300 && !index.getJob(job).active(); i++) Thread.sleep(200);
            assertTrue(index.getJob(job).active(), () -> "unpublished " + job);
            assertTrue(index.search("docs", "storage", 1).getFirst().content().contains("001.50"));
            var keys = index.jobKeys("docs");
            keys.configureQuota(config.namespace(), "docs", 1, 0);
            try (var held = JdbcRagKeys.reserveHost(db, config.namespace(), "docs", 0, 0)) {
                assertNotNull(held);
                assertEquals(75, cliStatus(db, config.namespace(), dir, job));
            }
            assertEquals(0, cliStatus(db, config.namespace(), dir, job));
            keys.configureQuota(config.namespace(), "docs", 0, 0);
            UnifiedIT.verifyShared(index, config.namespace(), "manual", job);
            var wrong = new EmbeddingModel("other-model", 128, 1, _ -> fail("must reject before sending text"));
            try (var other = JDocIndex.openWithModel(config, db, wrong)) {
                assertThrows(java.io.IOException.class, () -> other.search("docs", "storage", 1));
                assertThrows(java.io.IOException.class, () -> other.search("docs", "confidential", 1));
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void compatibleProviderThroughWorker(@TempDir Path dir) throws Exception {
        var db = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(db);
        String model = System.getenv("DOCINDEX_TEST_OLLAMA_MODEL");
        String url = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        var config = new JDocIndex.Config("openai-" + java.util.UUID.randomUUID(), dir,
                java.net.URI.create(url), model,
                new JDocIndex.Options(2048, dev.docindex.api.ReviewPolicy.ALLOW_UNPAGED, null, "eng", false));
        try (var http = java.net.http.HttpClient.newHttpClient()) {
            var nativeModel = IndexCommands.binding(http, java.util.Map.of("DOCINDEX_OLLAMA_URL", url));
            int dim = nativeModel.probe(model).dimensions();
            var binding = IndexCommands.binding(http, java.util.Map.of(
                    "DOCINDEX_EMBEDDING_PROVIDER", "openai", "DOCINDEX_EMBEDDING_URL", url + "/v1/",
                    "DOCINDEX_EMBEDDING_REVISION", "v1", "DOCINDEX_EMBEDDING_MODEL", model,
                    "DOCINDEX_EMBEDDING_DIMENSIONS", Integer.toString(dim)));
            try (var index = JDocIndex.openBound(config, db, binding);
                 var worker = JDocIndex.workerBound(config, db, binding)) {
                var profile = index.createCollection("docs");
                assertTrue(profile.usesProvider("openai"));
                assertThrows(java.io.IOException.class, () -> nativeModel.bind(profile));
                var file = java.nio.file.Files.writeString(dir.resolve("doc.txt"), "Safety valve 001.50 bar");
                var job = index.submit("docs", "manual", "first", file).jobId();
                worker.start();
                for (int i = 0; i < 300 && !index.getJob(job).active(); i++) Thread.sleep(200);
                assertTrue(index.getJob(job).active());
                assertTrue(index.search("docs", "valve", 1).getFirst().content().contains("001.50"));
            }
        }
    }

    @Test void persistAndReplace(@TempDir Path dir) throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        var model = EmbeddingModel.characterNgrams(128);
        VectorStore.Factory pg = (name, dim) -> new PgVectors(db, name, dim);
        var splitter = Splitters.recursive(40);
        String collection;
        try (var index = RagIndex.open(dir, "a", model, pg)) {
            collection = index.collection();
            index.put("a", 1, "red kite", splitter);
            index.put("b", 1, "yellow bird", splitter);
            assertEquals("b", index.nearest("yellow bird", 1).getFirst().passage().source());
        }
        try (var index = RagIndex.open(dir, "a", model, pg)) {
            assertEquals(collection, index.collection());
            assertEquals(new RagIndex.Audit(2, 0, 0), index.reconcile(false));
            try (var c = db.getConnection(); var stmt = c.createStatement()) {
                String table = "public." + VectorStore.collectionName(collection);
                assertEquals(1, stmt.executeUpdate("DELETE FROM " + table + " WHERE id=(SELECT id FROM " + table + " LIMIT 1)"));
            }
            assertEquals(new RagIndex.Drift(1, 0, 0), index.verifyVectors(false));
            assertEquals(new RagIndex.Audit(2, 1, 0), index.reconcile(false));
            assertEquals(new RagIndex.Audit(2, 1, 1), index.reconcile(true));
            assertEquals(new RagIndex.Audit(2, 0, 0), index.reconcile(false));
            assertEquals("a", index.nearest("red kite", 1).getFirst().passage().source());
            index.put("a", 2, "blue sky", splitter);
            index.delete("b", 2);
            index.rebuild();
            assertEquals("blue sky", index.nearest("red kite", 5).getFirst().passage().text());
            try (var c = db.getConnection(); var s = c.createStatement();
                 var rows = s.executeQuery("SELECT count(*) FROM public." + VectorStore.collectionName(collection))) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        }
    }
}
