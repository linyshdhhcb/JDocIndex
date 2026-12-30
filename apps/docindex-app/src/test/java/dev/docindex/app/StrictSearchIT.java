package dev.docindex.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.docindex.api.DocumentChunk;
import dev.docindex.app.jdbc.IndexPipeline;
import dev.docindex.app.jdbc.JobEmbeddings;
import dev.docindex.app.jdbc.TaskSearch;
import dev.docindex.app.jdbc.TaskSnapshot;
import dev.docindex.core.chunk.HeadingChunker;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.server.IndexHttpServer;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;

import static org.junit.jupiter.api.Assertions.*;

class StrictSearchIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String token = UUID.randomUUID().toString();
    private final HttpClient http = HttpClient.newHttpClient();
    private final JdbcConnectionPool db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
    private JDocIndex.DocumentIndexer index;
    private IndexHttpServer server;
    private String profile;
    private final AtomicInteger encodings = new AtomicInteger();
    private Runnable onEncode = () -> {};

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        JDocIndex.migrate(db);
        var config = new JDocIndex.Config("lab", root, URI.create("http://localhost"), "char-bigram-v1",
                JDocIndex.Options.defaults());
        var local = EmbeddingModel.characterNgrams(512);
        var counter = new EmbeddingModel(local.identity(), 512, 1, texts -> {
            encodings.incrementAndGet();
            onEncode.run();
            return local.embed(texts);
        });
        index = JDocIndex.openBound(config, db, JobEmbeddings.fixed("local", config.model(), counter));
        profile = index.createCollection("docs").profileHash();
        encodings.set(0);
        server = new IndexHttpServer(index, 0, token, "127.0.0.1");
        server.start();
    }

    @AfterEach void cleanup() {
        server.close();
        index.close();
        db.dispose();
        http.close();
    }

    private ObjectNode request() {
        var body = JSON.createObjectNode().put("mode", "strict-v1").put("scan", "BATCH")
                .put("collection", "docs").put("query", "evidence").put("limit", 24)
                .put("window", 50).put("lexical", 1).put("vector", 0)
                .put("requestId", UUID.randomUUID().toString()).put("batchCount", 1)
                .put("profileHash", profile).put("authorizationVersion", "b".repeat(64)).put("batchNo", 1);
        body.putArray("sources").addObject().put("sourceKey", "a").put("generation", 1);
        return body;
    }

    private HttpResponse<String> send(ObjectNode body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/v1/search/advanced"))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(20)).POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    // Pre-seed deterministic, published H2 fixtures so the scale test measures retrieval rather than parsing.
    private void load(Map<String, List<String>> sources) throws Exception {
        String scope = TaskSnapshot.scope("lab", "docs");
        var pipeline = IndexPipeline.DEFAULT.version();
        try (var c = db.getConnection();
             var job = c.prepareStatement("""
                     INSERT INTO jdi_job_v1(id,scope_id,src,generation,request_id,stage,completed,total,pipeline)
                     VALUES(?,?,?,1,?,'PUBLISHED',?,?,?)
                     """);
             var head = c.prepareStatement("INSERT INTO jdi_head_v1 VALUES(?,?,1,?)");
             var entry = c.prepareStatement("""
                     INSERT INTO jdi_entry_v1(job_id,seq,chunk_json,embedding,provenance) VALUES(?,?,?,?,'{}')
                     """)) {
            c.setAutoCommit(false);
            for (var source : sources.entrySet()) {
                var key = source.getKey();
                var id = UUID.randomUUID();
                var owner = new DocumentChunk.Scope("lab", "docs", key, 1);
                job.setObject(1, id);
                job.setString(2, scope);
                job.setString(3, key);
                job.setString(4, key);
                job.setInt(5, source.getValue().size());
                job.setInt(6, source.getValue().size());
                job.setString(7, pipeline);
                job.addBatch();
                head.setString(1, scope);
                head.setString(2, key);
                head.setObject(3, id);
                head.addBatch();
                for (int i = 0; i < source.getValue().size(); i++) {
                    var text = source.getValue().get(i);
                    var chunk = new DocumentChunk(HeadingChunker.chunkId(owner, i), i, List.of(), text, text,
                            "f".repeat(64), List.of(new DocumentChunk.SourceRange(i, 0, text.length())));
                    entry.setObject(1, id);
                    entry.setInt(2, i);
                    entry.setString(3, JSON.writeValueAsString(chunk));
                    entry.setBytes(4, java.nio.ByteBuffer.allocate(2048).putFloat(1).array());
                    entry.addBatch();
                }
            }
            job.executeBatch();
            head.executeBatch();
            entry.executeBatch();
            c.commit();
        }
    }

    @Test void rejectInvalidShapesBeforeModelCalls() throws Exception {
        var empty = request();
        empty.putArray("sources");
        assertEquals(400, send(empty).statusCode());
        var duplicate = request();
        duplicate.withArray("sources").add(duplicate.at("/sources/0").deepCopy());
        assertEquals(400, send(duplicate).statusCode());
        var wrongType = request();
        ((ObjectNode) wrongType.at("/sources/0")).put("generation", "1");
        assertEquals(400, send(wrongType).statusCode());
        for (var invalid : List.of(request().put("batchNo", 2), request().put("limit", 0),
                request().put("batchCount", 25), request().put("scan", "GLOBAL").put("batchCount", 2),
                request().put("requestId", "not-a-uuid"), request().put("authorizationVersion", "a"),
                request().put("window", "50"), request().put("phraseBoost", .1), request().put("mode", "other"))) {
            assertEquals(400, send(invalid).statusCode());
        }
        var missing = request();
        missing.remove("authorizationVersion");
        assertEquals(400, send(missing).statusCode());
        var oversized = request();
        for (int i = 100; i < 200; i++) {
            oversized.withArray("sources").addObject().put("sourceKey", "s" + i).put("generation", 1);
        }
        assertEquals(400, send(oversized).statusCode());
        assertEquals(0, encodings.get());
    }

    @Test void preserveEquivalentTermsAndValidateEvenTheNonHit() throws Exception {
        assertEquals(409, send(request()).statusCode());
        load(Map.of("a", List.of("evidence alpha beta", "evidence beta alpha"), "b", List.of("different")));
        var body = request();
        body.withArray("sources").addObject().put("sourceKey", "b").put("generation", 1);
        var response = send(body);
        assertEquals(200, response.statusCode());
        var wire = JSON.readTree(response.body());
        var receipt = wire.get("receipt");
        for (String field : List.of("mode", "scan", "requestId", "batchCount", "batchNo", "profileHash", "authorizationVersion")) {
            assertEquals(body.get(field), receipt.get(field));
        }
        assertEquals(2, receipt.get("verifiedCount").intValue());
        assertEquals("0f4b05c578534d961d6bd88f9701727e4eccc7d30712e5c350318a0c33bc790c",
                receipt.get("manifestSha256").asText());
        var rows = wire.get("results");
        assertEquals(2, rows.size());
        assertNotEquals(rows.at("/0/hit/chunkId"), rows.at("/1/hit/chunkId"));
        for (var row : rows) {
            assertEquals(1, row.path("trace").size());
            assertEquals("a", row.at("/hit/sourceKey").asText());
            assertEquals(row.get("hit"), row.at("/context/0"));
        }
        assertEquals(0, encodings.get());
        var old = JSON.createObjectNode().put("collection", "docs").put("query", "evidence").put("vector", 0);
        old.putArray("sources").add("a");
        assertEquals(1, JSON.readTree(send(old).body()).size());
        assertEquals(409, send(request().put("profileHash", "f".repeat(64))).statusCode());
        assertEquals(403, send(body).statusCode());
        body.put("requestId", UUID.randomUUID().toString());
        ((ObjectNode) body.at("/sources/1")).put("generation", 2);
        var stale = send(body.put("vector", 1));
        assertEquals(409, stale.statusCode());
        assertEquals("{\"errorCode\":\"SNAPSHOT_MISMATCH\"}", stale.body());
        assertEquals(0, encodings.get());
    }

    @Test void scopeChangeAndPartialAuthorizationRejectEveryHit() throws Exception {
        load(Map.of("a", List.of("evidence"), "b", List.of("other")));
        var manifest = new TaskSearch.Manifest(profile, Map.of("a", 1L, "b", 1L));
        var keys = index.jobKeys("docs");
        var grant = keys.issue("lab", "docs", new JdbcRagKeys.Policy(Set.of(JOB_QUERY), Map.of("a", Set.of(JOB_SEARCH))),
                java.time.Instant.now().plusSeconds(60));
        try (var reader = index.authorized("docs", grant.token())) {
            assertThrows(SecurityException.class, () -> reader.strict("docs", "evidence", manifest, 1, 1));
            assertThrows(SecurityException.class, () -> reader.recheck("docs", manifest));
            assertEquals(0, encodings.get());
        }
        index.recheck("docs", manifest);
        onEncode = () -> {
            assertEquals(0, db.getActiveConnections());
            try (var c = db.getConnection(); var stmt = c.createStatement()) {
                assertEquals(1, stmt.executeUpdate("UPDATE jdi_job_v1 SET generation=2 WHERE src='b'"));
            } catch (java.sql.SQLException e) {
                throw new AssertionError(e);
            }
        };
        assertThrows(TaskSearch.SnapshotMismatch.class, () -> index.strict("docs", "evidence", manifest, 1, 1));
        assertThrows(TaskSearch.SnapshotMismatch.class, () -> index.recheck("docs", manifest));
        assertEquals(1, encodings.get());
    }

    @Test void exactBatchLimitAndActivePipelineAreChecked() throws Exception {
        var data = new TreeMap<String, List<String>>();
        for (int i = 100; i <= 200; i++) data.put("n" + i, List.of(i == 200 ? "evidence" : "other"));
        load(data);
        var batch = request().put("batchCount", 2);
        var keys = batch.putArray("sources");
        for (String source : data.headMap("n200").keySet()) {
            keys.addObject().put("sourceKey", source).put("generation", 1);
        }
        var early = JSON.readTree(send(batch).body());
        assertEquals(100, early.at("/receipt/verifiedCount").asInt());
        assertTrue(early.required("results").isEmpty());
        batch.put("batchNo", 2);
        batch.putArray("sources").addObject().put("sourceKey", "n200").put("generation", 1);
        var last = JSON.readTree(send(batch).body());
        assertEquals("n200", last.at("/results/0/hit/sourceKey").asText());
        try (var c = db.getConnection(); var stmt = c.createStatement()) {
            assertEquals(1, stmt.executeUpdate("UPDATE jdi_job_v1 SET pipeline='changed' WHERE src='n200'"));
        }
        batch.put("requestId", UUID.randomUUID().toString()).put("batchNo", 1).put("batchCount", 1);
        assertEquals(409, send(batch.put("vector", 1)).statusCode());
        assertEquals(0, encodings.get());
    }

    @Test void httpBatchesShareOneQueryEncodingAndDisallowReplay() throws Exception {
        load(Map.of("a", List.of("evidence"), "b", List.of("evidence")));
        var part = request().put("vector", 1).put("batchCount", 2);
        var first = send(part);
        assertEquals(200, first.statusCode());
        part.put("batchNo", 2);
        part.putArray("sources").addObject().put("sourceKey", "b").put("generation", 1);
        var second = send(part);
        assertEquals(200, second.statusCode());
        assertNotEquals(JSON.readTree(first.body()).required("ticket"), JSON.readTree(second.body()).required("ticket"));
        assertEquals(403, send(part).statusCode());
        assertEquals(1, encodings.get());
    }

    @Test void oneEncodingFor101SourcesThenExplicitCloseOrStaleScopeDiscardsIt() throws Exception {
        var data = new TreeMap<String, List<String>>();
        var first = new TreeMap<String, Long>();
        for (int i = 100; i <= 200; i++) {
            data.put("s" + i, List.of("evidence"));
            if (i < 200) first.put("s" + i, 1L);
        }
        load(data);
        var one = new TaskSearch.Manifest(profile, first);
        var last = new TaskSearch.Manifest(profile, Map.of("s200", 1L));
        var reused = new TaskSearch.QueryEncoding();
        try (reused) {
            reused.bind("1".repeat(64));
            assertEquals(8, index.strict("docs", "evidence", one, 8, 1, reused).size());
            var hit = index.strict("docs", "evidence", last, 8, 1, reused).getFirst();
            assertEquals("s200", hit.hit().sourceKey());
            assertEquals(2, hit.trace().size());
            assertEquals(1, encodings.get());
        }
        assertThrows(TaskSearch.SnapshotMismatch.class, () -> reused.bind("1".repeat(64)));
        try (var failed = new TaskSearch.QueryEncoding()) {
            failed.bind("2".repeat(64));
            index.strict("docs", "evidence", one, 8, 1, failed);
            var stale = new TaskSearch.Manifest(profile, Map.of("s200", 2L));
            assertThrows(TaskSearch.SnapshotMismatch.class, () -> index.strict("docs", "evidence", stale, 8, 1, failed));
            assertThrows(TaskSearch.SnapshotMismatch.class, () -> index.strict("docs", "evidence", last, 8, 1, failed));
            assertEquals(2, encodings.get());
        }
        try (var changed = new TaskSearch.QueryEncoding()) {
            changed.bind("3".repeat(64));
            index.strict("docs", "evidence", last, 8, 1, changed);
            assertThrows(TaskSearch.SnapshotMismatch.class, () -> index.strict("docs", "other", one, 8, 1, changed));
            assertEquals(3, encodings.get());
        }
    }

    @Test void globalRankingIncludesTheLastOfTwentyFiveSourceBatches() throws Exception {
        var sources = new TreeMap<String, List<String>>();
        var manifest = new TreeMap<String, Long>();
        for (int i = 1; i <= 2401; i++) {
            String key = String.format(Locale.ROOT, "s%04d", i);
            manifest.put(key, 1L);
            sources.put(key, List.of(i == 2401 ? "evidence" : "background"));
        }
        load(sources);
        var body = request().put("scan", "GLOBAL").put("limit", 8);
        var subset = body.putArray("sources");
        for (var key : sources.tailMap("s1601").keySet()) subset.addObject().put("sourceKey", key).put("generation", 1);
        var response = send(body);
        assertEquals(200, response.statusCode());
        var wire = JSON.readTree(response.body());
        assertEquals(801, wire.at("/receipt/verifiedCount").intValue());
        assertEquals("s2401", wire.at("/results/0/hit/sourceKey").asText());
        var result = index.strict("docs", "evidence", new TaskSearch.Manifest(profile, manifest), 24, 0);
        assertEquals(1, result.size());
        assertEquals("s2401", result.getFirst().hit().sourceKey());
        assertEquals(0, encodings.get());
        result = index.strict("docs", "evidence", new TaskSearch.Manifest(profile, manifest), 8, 1);
        assertTrue(result.stream().anyMatch(row -> row.hit().sourceKey().equals("s2401")));
        assertEquals(1, encodings.get());
        manifest.put("s0001", 2L);
        assertThrows(TaskSearch.SnapshotMismatch.class, () ->
                index.strict("docs", "evidence", new TaskSearch.Manifest(profile, manifest), 24, 1));
        assertEquals(1, encodings.get());
    }
}
