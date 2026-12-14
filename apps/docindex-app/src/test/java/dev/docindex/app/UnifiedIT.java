package dev.docindex.app;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.server.IndexHttpServer;

import dev.docindex.rag.EmbeddingModel;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class UnifiedIT {
    @org.junit.jupiter.api.RepeatedTest(3) void boundedConcurrentClaims(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("queue"));
        JDocIndex.migrate(db);
        var config = new JDocIndex.Config("tenant", root.resolve("data"), URI.create("http://localhost"),
                "test", JDocIndex.Options.defaults());
        var model = EmbeddingModel.characterNgrams(128);
        try (var index = JDocIndex.openWithModel(config, db, model);
             var worker = JDocIndex.workerWithModel(config, db, model);
             var connection = db.getConnection(); var sql = connection.createStatement()) {
            index.createCollection("docs");
            UnifiedIT.lostLease(db, index, "tenant");
            for (int i = 0; i < 3; i++) {
                var file = Files.writeString(root.resolve(i + ".txt"), "pressure " + i);
                index.submit("docs", "pump" + i, "id" + i, file);
            }
            assertThrows(IllegalArgumentException.class, () -> worker.start(0));
            assertThrows(IllegalArgumentException.class, () -> worker.start(65));
            worker.start(2);
            assertThrows(IllegalStateException.class, () -> worker.start(2));
            int peak = 0;
            long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
            while (true) {
                try (var rows = sql.executeQuery("SELECT stage, COUNT(*) FROM jdi_job_v1 GROUP BY stage")) {
                    int ready = 0;
                    while (rows.next()) {
                        assertNotEquals("FAILED", rows.getString(1), worker.lastDispatchSqlState());
                        assertNotEquals("REJECTED", rows.getString(1));
                        if ("RUNNING".equals(rows.getString(1))) peak = Math.max(peak, rows.getInt(2));
                        if ("REVIEW_REQUIRED".equals(rows.getString(1))) ready = rows.getInt(2);
                    }
                    if (ready == 3) break;
                }
                assertTrue(System.nanoTime() < deadline, worker.lastDispatchSqlState());
                Thread.sleep(50);
            }
            assertEquals(2, peak);
            assertFalse(worker.shutdownStatus().closeFinished());
            worker.close();
            worker.awaitTermination();
            assertTrue(worker.shutdownStatus().clean(), worker.shutdownStatus().toString());
        }
    }

    static void lostLease(javax.sql.DataSource db, JDocIndex.DocumentIndexer index, String namespace) throws Exception {
        var keys = index.jobKeys("docs");
        keys.configureQuota(namespace, "docs", 1, 0);
        var failure = assertThrows(java.sql.SQLException.class, () ->
                index.submit("docs", "late", "expired", "late.txt", () -> {
                    try (var c = db.getConnection(); var s = c.createStatement()) {
                        assertEquals(1, s.executeUpdate("UPDATE jdi_permit_v1 SET expires_ms=0"));
                    } catch (java.sql.SQLException e) { throw new java.io.IOException(e); }
                    return new java.io.ByteArrayInputStream(new byte[]{65});
                }));
        assertEquals("53000", failure.getSQLState());
        keys.configureQuota(namespace, "docs", 0, 0);
    }

    static void verifyShared(JDocIndex.DocumentIndexer index, String ns, String source, UUID id) throws Exception {
        var keys = index.jobKeys("docs");
        var token = keys.issue(ns, "docs", new JdbcRagKeys.Policy(Set.of(JOB_QUERY),
                Map.of(source, Set.of(JOB_SEARCH, JOB_STATUS))), Instant.now().plusSeconds(120));
        var denied = keys.issue(ns, "docs", new JdbcRagKeys.Policy(Set.of(JOB_QUERY), Map.of()),
                Instant.now().plusSeconds(120));
        try (var server = new IndexHttpServer(index, 0, null, null, true);
             var http = HttpClient.newHttpClient();
             var reader = index.authorized("docs", token.token());
             var limited = index.authorized("docs", denied.token())) {
            server.start();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/v1/jobs/" + id))
                    .header("X-Collection", "docs").header("Authorization", "Bearer " + token.token()).build();
            assertEquals(200, http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            keys.configureQuota(ns, "docs", 1, 3);
            try (var replica = new IndexHttpServer(index, 0, null, null, true)) {
                replica.start();
                var second = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + replica.port() + "/v1/jobs/" + id))
                        .header("X-Collection", "docs").header("Authorization", "Bearer " + token.token()).build();
                try (var held = reader.reserveRequest(0, 0)) {
                    assertNotNull(held);
                    assertThrows(JDocIndex.CollectionLimit.class, () -> reader.getJob(id));
                    assertThrows(JDocIndex.CollectionLimit.class, () -> index.search("docs", "pressure", 1));
                    assertTrue(held.renew());
                    assertEquals(429, http.send(second, HttpResponse.BodyHandlers.discarding()).statusCode());
                }
                assertEquals(200, http.send(second, HttpResponse.BodyHandlers.discarding()).statusCode());
                assertEquals(id, reader.getJob(id).id());
                assertEquals(429, http.send(second, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
            keys.configureQuota(ns, "docs", 0, 0);
            var hybrid = dev.docindex.app.jdbc.TaskSearch.Options.hybrid(1);
            assertTrue(limited.advanced("docs", "pressure", hybrid, null).isEmpty());
            var advanced = reader.advanced("docs", source.equals("manual") ? "storage" : "pressure", hybrid, dev.docindex.rag.Retrieval.phraseBoost(0.2));
            assertEquals(source, advanced.getFirst().hit().sourceKey());
            assertTrue(advanced.getFirst().trace().size() >= 2);
            var onlyOther = new dev.docindex.app.jdbc.TaskSearch.Options(hybrid.plan(), 1, 1, java.util.List.of(),
                    new dev.docindex.app.jdbc.TaskSearch.Filter(java.util.List.of("other"), 1, 20));
            assertTrue(reader.advanced("docs", "pressure", onlyOther, null).isEmpty());
            assertTrue(limited.search("docs", "pressure", 1).isEmpty());
            assertEquals(source, reader.search("docs", "pressure", 1).getFirst().sourceKey());
            assertThrows(SecurityException.class, () -> reader.delete("docs", source, "denied"));
            assertThrows(SecurityException.class, () -> reader.jobKeys("docs"));
            assertThrows(SecurityException.class, () -> reader.createCollection("forbidden"));
            assertThrows(SecurityException.class, () -> reader.cancel(id));
            assertTrue(keys.revoke(token.id()));
            assertThrows(SecurityException.class, () -> reader.getJob(id));
            assertEquals(401, http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test void rescansAndPrunesOnlyOwnedSources(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("db"));
        JDocIndex.migrate(db);
        var config = new JDocIndex.Config("tenant", root.resolve("managed"), URI.create("http://localhost"),
                "test", JDocIndex.Options.defaults());
        Path scan = Files.createDirectory(root.resolve("inbox"));
        Path file = Files.writeString(scan.resolve("test.txt"), "first");
        try (var index = JDocIndex.openWithModel(config, db, EmbeddingModel.characterNgrams(64))) {
            index.createCollection("docs");
            var manual = index.submit("docs", "manual", "direct", file);
            assertEquals(1, index.scan(scan, "docs", false).files());
            assertEquals(0, index.scan(scan, "docs", true).pruned());
            assertEquals(0, index.gc("docs", 0, false).candidates());
            Files.writeString(file, "revision");
            index.scan(scan, "docs", false);
            assertEquals(1, index.gc("docs", 0, false).candidates());
            Files.delete(file);
            assertEquals(1, index.scan(scan, "docs", true).pruned());
            try (var c = db.getConnection(); var s = c.createStatement();
                 var rows = s.executeQuery("SELECT blocks_added,blocks_removed FROM jdi_job_v1 WHERE stage='DELETED'")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getObject(1));
                assertEquals(0, rows.getObject(2)); // neither scanned revision had been published
                assertFalse(rows.next());
            }
            assertEquals(2, index.gc("docs", 0, true).purged());
            assertEquals(0, index.gc("docs", 0, true).purged());
            assertEquals("ACCEPTED", index.getJob(manual.jobId()).status());
        }
    }

    @Test void originalContracts(@TempDir Path parent) throws Exception {
        var root = Files.createDirectory(parent.resolve("data"));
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
            var evidence = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                    index.search("docs", "pressure", 1).getFirst().provenanceJson());
            assertTrue(evidence.has("inputSha256") && evidence.has("qualityConclusion") && evidence.has("tokens"));
            verifyShared(index, "tenant", "pump", id);
            var archive = parent.resolve("archive");
            var restored = parent.resolve("restore");
            {
                var target = new JdbcDataSource();
                target.setURL("jdbc:h2:file:" + root.resolve("restored-db"));
                var keys = index.jobKeys("docs");
                var token = keys.issue("tenant", "docs", new JdbcRagKeys.Policy(Set.of(JOB_QUERY), Map.of()),
                        Instant.now().plusSeconds(120));
                assertEquals(1, H2Archive.backup(db, root, archive).generations());
                assertTrue(keys.revoke(token.id()));
                var dump = archive.resolve("index.dump");
                var original = Files.readAllBytes(dump);
                Files.writeString(dump, "broken");
                assertThrows(java.io.IOException.class, () -> H2Archive.restore(target, restored, archive));
                assertFalse(Files.exists(restored));
                Files.write(dump, original);
                assertEquals(1, H2Archive.restore(target, restored, archive).generations());
                assertThrows(java.io.IOException.class, () -> H2Archive.restore(target, restored, archive));
                var copy = new JDocIndex.Config("tenant", restored, config.ollama(), config.model(), config.options());
                try (var reopened = JDocIndex.openWithModel(copy, target, model)) {
                    assertThrows(SecurityException.class, () -> reopened.authorized("docs", token.token()));
                    assertTrue(reopened.getJob(id).active());
                    assertEquals(index.search("docs", "pressure", 1), reopened.search("docs", "pressure", 1));
                }
            }
            assertEquals("UNCHANGED", index.submit("docs", "pump", "repeat", input).status());
            Files.writeString(input, "Rated pressure 2.00 bar.");
            var another = index.submit("docs", "pump", "next", input);
            assertEquals("CANCELLED", index.cancel(another.jobId()));
            assertTrue(index.getJob(id).active());
            assertEquals(1, index.gc("docs", 0, false).candidates());
            assertEquals(1, index.gc("docs", 0, true).purged());
            assertTrue(index.search("docs", "pressure", 1).getFirst().content().contains("1.50"));
            assertEquals("DELETED", index.delete("docs", "pump", "delete").status());
            assertTrue(index.search("docs", "pressure", 1).isEmpty());
        }
    }
}
