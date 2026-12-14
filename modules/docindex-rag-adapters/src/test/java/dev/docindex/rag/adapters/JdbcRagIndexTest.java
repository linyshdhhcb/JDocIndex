package dev.docindex.rag.adapters;

import dev.docindex.rag.jdbc.RagApiKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.rag.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class JdbcRagIndexTest {
    @Test void verifiedGrantOnlyCachesAuthorizedRowsAndRechecksRevocation(@TempDir Path dir) throws Exception {
        var db = database(dir);
        var owner = new JdbcRagIndex(db, "tenant", "docs", MODEL, OWNER);
        owner.put("secret", 1, "hidden", SPLIT);
        owner.put("public", 1, "visible", SPLIT);
        dev.docindex.rag.jdbc.JdbcRagKeys.install(db);
        var keys = new dev.docindex.rag.jdbc.JdbcRagKeys(db, MODEL);
        var grant = keys.issue("tenant", "docs", new dev.docindex.rag.jdbc.JdbcRagKeys.Policy(
                java.util.Set.of(JdbcRagIndex.Action.QUERY, JdbcRagIndex.Action.SEARCH),
                java.util.Map.of("secret", java.util.Set.of())), java.time.Instant.now().plusSeconds(180));
        var reader = keys.authenticate(grant.token());
        for (int i = 0; i < 3; i++) {
            var matches = reader.search("hidden", 10);
            assertEquals(1, matches.size());
            assertEquals("public", matches.getFirst().passage().source());
        }
        assertTrue(keys.revoke(grant.id()));
        assertThrows(SecurityException.class, () -> reader.search("hidden", 10));
    }

    @Test void deltaProtectsUnchangedDatabaseRows(@TempDir Path dir) throws Exception {
        var db = database(dir);
        var calls = new AtomicInteger();
        var model = new EmbeddingModel("delta", 64, 2, texts -> {
            calls.addAndGet(texts.size());
            return MODEL.embed(texts);
        });
        var idx = new JdbcRagIndex(db, "t", "docs", model, OWNER);
        var split = Splitters.recursive(4);
        idx.put("x", 1, "aaaabbbbcccc", split);
        // A full delete/reinsert would violate this foreign key even inside a transaction.
        try (var c = db.getConnection(); var s = c.createStatement()) {
            s.execute("CREATE TABLE pin(scope_id CHAR(64), source_id CHAR(64), ordinal_no INT, "
                    + "FOREIGN KEY(scope_id,source_id,ordinal_no) REFERENCES jdi_chunk_v1(scope_id,source_id,ordinal_no))");
            s.execute("INSERT INTO pin SELECT scope_id,source_id,ordinal_no FROM jdi_chunk_v1 WHERE ordinal_no=0");
        }
        idx.put("x", 2, "aaaaddddcccc", split);
        assertEquals(4, calls.get());
        idx.put("x", 3, "aaaacccc", split);
        assertEquals(4, calls.get());
        assertEquals(2, idx.search("cccc", 3).size());
    }

    @Test void cachedScanRechecksPermissionAndGeneration(@TempDir Path dir) throws Exception {
        var db = database(dir);
        var grant = new AtomicBoolean(true);
        var reader = new JdbcRagIndex(db, "a", "docs", MODEL,
                (t, c, s, action) -> s.isEmpty() || grant.get());
        var writer = new JdbcRagIndex(db, "a", "docs", MODEL, OWNER);
        writer.put("x", 1, "first", SPLIT);
        assertEquals("first", reader.search("first", 1).getFirst().passage().text());
        grant.set(false);
        assertTrue(reader.search("first", 1).isEmpty());
        grant.set(true);
        writer.put("x", 2, "second", SPLIT);
        assertEquals("second", reader.search("second", 1).getFirst().passage().text());
        writer.delete("x", 3);
        assertTrue(reader.search("second", 1).isEmpty());
    }

    private static final EmbeddingModel MODEL = EmbeddingModel.characterNgrams(64);
    private static final ChunkStrategy SPLIT = Splitters.recursive(32);
    private static final JdbcRagIndex.Access OWNER = (t, c, s, a) -> true;

    private JdbcDataSource database(Path dir) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + dir.resolve("catalog").toAbsolutePath() + ";LOCK_TIMEOUT=10000");
        JdbcRagIndex.install(db);
        return db;
    }

    @Test void projectionFailureFallsBack(@TempDir Path dir) throws Exception {
        var index = new JdbcRagIndex(database(dir), "a", "docs", MODEL, OWNER);
        index.put("pump", 1, "pressure", SPLIT);
        var expected = index.search("pressure", 1);
        for (boolean failRefresh : new boolean[]{true, false}) {
            var broken = new JdbcRagIndex.Refreshable() {
                public String scopeId() { return index.scopeId(); }
                public java.util.UUID generation() { return new java.util.UUID(0, 1); }
                public void refresh() throws java.sql.SQLException {
                    if (failRefresh) throw new java.sql.SQLException("refresh");
                }
                public java.util.List<JdbcRagIndex.ChunkKey> nearest(java.util.List<Float> vector, int count)
                        throws java.io.IOException { throw new java.io.IOException("reader"); }
            };
            assertEquals(expected, index.accelerated(broken).search("pressure", 1));
        }
    }

    @Test void authenticatedHttpTenantIsolation(@TempDir Path dir) throws Exception {
        var db = database(dir);
        var keys = new RagApiKeys(db, MODEL, java.time.Clock.systemUTC());
        var expiry = java.time.Instant.now().plusSeconds(300);
        var a = keys.issue("a", "docs", OWNER, expiry);
        var b = keys.issue("b", "docs", OWNER, expiry);
        var session = keys.authenticate(a.token());
        assertFalse(a.toString().contains(a.token()));
        assertThrows(IllegalArgumentException.class, () -> keys.issue("b", "docs", OWNER, java.time.Instant.EPOCH));
        session.put("shared", 1, "red", SPLIT);
        keys.authenticate(b.token()).put("shared", 1, "blue", SPLIT);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/retrieval", new DifyKnowledge("manual", keys, 4));
        server.start();
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            var url = java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/retrieval");
            var payload = """
                    {"knowledge_id":"manual","query":"blue","retrieval_setting":{"top_k":1,"score_threshold":0}}
                    """;
            var tokens = java.util.List.of(a.token(), b.token(), "wrong", a.token());
            for (int i = 0; i < tokens.size(); i++) {
                String token = tokens.get(i);
                var request = java.net.http.HttpRequest.newBuilder(url).header("Authorization", "Bearer " + token)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(payload)).build();
                var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
                if (i >= 2) {
                    assertEquals(401, response.statusCode());
                    continue;
                }
                assertEquals(200, response.statusCode());
                boolean first = token.equals(a.token());
                assertEquals(first ? "red" : "blue", AdapterJson.JSON.readTree(response.body())
                        .path("records").get(0).path("content").asText());
                if (first) keys.revoke(a.id());
            }
            assertThrows(SecurityException.class, () -> session.search("blue", 1));
            assertThrows(SecurityException.class, () -> session.delete("shared", 2));
        } finally { server.stop(0); }
    }

    @Test void diskPagingAndAccess(@TempDir Path dir) throws Exception {
        var db = database(dir);
        var writer = new JdbcRagIndex(db, "a", "manual", MODEL, OWNER);
        var other = new JdbcRagIndex(db, "b", "manual", MODEL, OWNER);
        assertTrue(writer.put("private", 1, "secret", SPLIT));
        assertTrue(writer.put("shared", 1, "abc".repeat(257), Splitters.recursive(3)));
        assertTrue(other.put("shared", 1, "secret", SPLIT));
        var offline = new EmbeddingModel(MODEL.identity(), MODEL.dimensions(), 1, _ -> fail("duplicate inference"));
        assertFalse(new JdbcRagIndex(db, "a", "manual", offline, OWNER).put("private", 1, "secret", SPLIT));
        assertEquals(258, writer.search("abc", 300).size());
        var enabled = new AtomicBoolean(true);
        var reader = new JdbcRagIndex(database(dir), "a", "manual", MODEL, (tenant, collection, source, action) ->
                enabled.get() && tenant.equals("a") && collection.equals("manual") &&
                        (action == JdbcRagIndex.Action.QUERY ||
                                action == JdbcRagIndex.Action.SEARCH && source.equals("shared")));
        assertEquals("abc", reader.search("secret", 1).getFirst().passage().text());
        assertThrows(SecurityException.class, () -> reader.delete("shared", 2));
        assertThrows(SecurityException.class, () -> reader.put("shared", 2, "tamper", SPLIT));
        enabled.set(false);
        assertThrows(SecurityException.class, () -> reader.search("abc", 1));
        assertTrue(writer.delete("shared", 2));
        assertFalse(writer.delete("shared", 2));
        assertThrows(IllegalArgumentException.class, () -> writer.put("shared", 1, "abc", SPLIT));
        assertEquals(1, writer.search("abc", 300).size());
        assertEquals("secret", other.search("abc", 1).getFirst().passage().text());
    }

    @Test void concurrentPublication(@TempDir Path dir) throws Exception {
        var db = database(dir);
        try (var anchor = db.getConnection(); var pool = Executors.newFixedThreadPool(16)) {
            var ready = new CountDownLatch(1);
            var jobs = new ArrayList<Future<?>>();
            var inserted = new AtomicInteger();
            for (int n = 0; n < 64; n++) {
                int i = n;
                jobs.add(pool.submit(() -> {
                    var index = new JdbcRagIndex(db, "a", "docs", MODEL, OWNER);
                    ready.await();
                    if (index.put("same", 1, "shared", SPLIT)) inserted.incrementAndGet();
                    assertTrue(index.put("source" + i, 1, "article " + i, SPLIT));
                    assertFalse(index.search("article", 5).isEmpty());
                    return null;
                }));
            }
            ready.countDown();
            for (var job : jobs) job.get(60, TimeUnit.SECONDS);
            assertEquals(1, inserted.get());
            var index = new JdbcRagIndex(db, "a", "docs", MODEL, OWNER);
            assertEquals(65, index.search("article", 100).size());
            assertThrows(IllegalArgumentException.class, () -> index.put("same", 1, "conflict", SPLIT));
            try (var s = anchor.createStatement()) {
                s.execute("ALTER TABLE jdi_chunk_v1 ADD CONSTRAINT reject_second CHECK(ordinal_no < 1)");
            }
            assertThrows(java.io.IOException.class, () -> index.put("same", 2, "xyz".repeat(30), SPLIT));
            assertEquals("shared", index.search("shared", 1).getFirst().passage().text());
        }
    }
}
