package dev.docindex.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import dev.docindex.api.DocumentChunk;
import dev.docindex.app.JDocIndex;
import dev.docindex.app.jdbc.IndexPipeline;
import dev.docindex.app.jdbc.JobEmbeddings;
import dev.docindex.app.jdbc.TaskSnapshot;
import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rerank.http.HttpReranker;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;

import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class CandidateTicketsIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String QUERY = "evidence";
    private static final String AUTH = "b".repeat(64);
    private final AtomicLong time = new AtomicLong();
    private final AtomicInteger sends = new AtomicInteger();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final JdbcConnectionPool db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
    private final String request = UUID.randomUUID().toString();
    private String token;
    private String profile;
    private JDocIndex.DocumentIndexer index;
    private IndexHttpServer server;
    private volatile String upstream;
    private volatile JsonNode captured;

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        JDocIndex.migrate(db);
        var config = new JDocIndex.Config("fixture", root, URI.create("http://localhost"),
                "char-bigram-v1", JDocIndex.Options.defaults());
        index = JDocIndex.openBound(config, db,
                JobEmbeddings.fixed("local", config.model(), EmbeddingModel.characterNgrams(512)));
        profile = index.createCollection("docs").profileHash();
        token = principal();
        publish("a", "evidence evidence");
        publish("b", "evidence sample");
        publish("c", "unmatched");
    }

    private String principal() throws Exception {
        var policy = new JdbcRagKeys.Policy(Set.of(JOB_QUERY, JOB_SEARCH), Map.of());
        return index.jobKeys("docs").issue("fixture", "docs", policy, Instant.now().plusSeconds(120)).token();
    }

    private void publish(String source, String text) throws Exception {
        String scope = TaskSnapshot.scope("fixture", "docs");
        var id = UUID.randomUUID();
        var chunk = new DocumentChunk("same", 0, List.of(), text, text, text, List.of());
        try (var c = db.getConnection();
             var job = c.prepareStatement("""
                     INSERT INTO jdi_job_v1(id,scope_id,src,generation,request_id,stage,completed,total,pipeline)
                     VALUES(?,?,?,1,?,'PUBLISHED',1,1,?)
                     """);
             var head = c.prepareStatement("INSERT INTO jdi_head_v1 VALUES(?,?,1,?)");
             var entry = c.prepareStatement("""
                     INSERT INTO jdi_entry_v1(job_id,seq,chunk_json,embedding,provenance) VALUES(?,0,?,X'','{}')
                     """)) {
            c.setAutoCommit(false);
            job.setObject(1, id);
            job.setString(2, scope);
            job.setString(3, source);
            job.setString(4, source);
            job.setString(5, IndexPipeline.DEFAULT.version());
            job.executeUpdate();
            head.setString(1, scope);
            head.setString(2, source);
            head.setObject(3, id);
            head.executeUpdate();
            entry.setObject(1, id);
            entry.setString(2, JSON.writeValueAsString(chunk));
            entry.executeUpdate();
            c.commit();
        }
    }

    private void start(CandidateTickets tickets) throws IOException {
        server = new IndexHttpServer(index, 0, null, null, true, tickets);
        server.start();
    }

    @AfterEach void close() {
        if (server != null) server.close();
        index.close();
        http.close();
        db.dispose();
    }

    private JsonNode send(String path, JsonNode body, int status) throws Exception {
        var post = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/v1/search/" + path))
                .header("Authorization", "Bearer " + token).header("X-Collection", "docs")
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(6))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var response = http.send(post, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private ObjectNode input(String requestId) {
        return JSON.createObjectNode().put("query", QUERY).put("collection", "docs")
                .put("requestId", requestId).put("authorizationVersion", AUTH).put("profileHash", profile);
    }

    private JsonNode batch(String requestId, int number, int count, String... sources) throws Exception {
        var body = input(requestId).put("mode", "strict-v1").put("scan", count == 1 ? "GLOBAL" : "BATCH")
                .put("batchNo", number).put("batchCount", count).put("vector", 0).put("lexical", 1)
                .put("window", 50).put("limit", 24);
        var rows = body.putArray("sources");
        for (var key : sources) rows.addObject().put("sourceKey", key).put("generation", 1);
        return send("advanced", body, 200);
    }

    private ObjectNode merge(String id) throws Exception {
        var body = input(id);
        var a = batch(id, 1, 3, "a");
        var b = batch(id, 2, 3, "b");
        var empty = batch(id, 3, 3, "c");
        assertTrue(empty.required("candidateIds").isEmpty());
        body.putArray("tickets").add(a.required("ticket")).add(b.required("ticket")).add(empty.required("ticket"));
        body.putArray("candidateIds").add(b.at("/candidateIds/0")).add(a.at("/candidateIds/0"));
        return body;
    }

    private ObjectNode single(String id) throws Exception {
        var body = input(id);
        var global = batch(id, 1, 1, "a", "b", "c");
        body.putArray("tickets").add(global.required("ticket"));
        body.set("candidateIds", global.required("candidateIds"));
        return body;
    }

    @Test void localScoringReturnsOnlyScoresAndPreservesCandidateOrder() throws Exception {
        start(CandidateTickets.configured("local"));
        int samples = Integer.getInteger("rerank.samples", 1);
        var times = new long[samples];
        for (int i = 0; i < samples; i++) {
            String id = UUID.randomUUID().toString();
            var body = merge(id);
            long start = System.nanoTime();
            var result = send("rerank", body, 200);
            times[i] = System.nanoTime() - start;
            assertEquals(id, result.required("requestId").textValue());
            assertEquals("LOCAL", result.required("mode").textValue());
            assertEquals(3, result.size());
            assertEquals(2, result.required("scores").size());
            assertTrue(result.at("/scores/1").doubleValue() > result.at("/scores/0").doubleValue());
            if (i == 0) send("rerank", body, 403);
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT, "RERANK LOCAL n=%d p50=%.2fms p95=%.2fms%n", samples,
                times[(samples - 1) / 2] / 1e6, times[(int) Math.ceil(samples * .95) - 1] / 1e6);
    }

    @Test void disabledDoesNotPretendToRerank() throws Exception {
        start(CandidateTickets.configured("off"));
        var result = send("rerank", single(request), 503);
        assertEquals("RERANK_DISABLED", result.required("errorCode").textValue());
    }

    @Test void mixedIncompleteReplayedOrExpiredTicketsCannotReachTheScorer() throws Exception {
        start(new CandidateTickets((q, hits) -> {
            sends.incrementAndGet();
            return List.of(.5, .5);
        }, time::get));
        var first = merge(request);
        var other = merge(UUID.randomUUID().toString());
        for (String field : List.of("documents", "model", "url", "key", "content")) {
            send("rerank", first.deepCopy().put(field, "unexpected"), 400);
        }
        send("rerank", first.deepCopy().put("query", "different"), 403);
        send("rerank", first.deepCopy().put("authorizationVersion", "e".repeat(64)), 403);
        send("rerank", first.deepCopy().put("profileHash", "d".repeat(64)), 403);
        var malformed = first.deepCopy();
        malformed.withArray("candidateIds").set(0, first.at("/candidateIds/1"));
        send("rerank", malformed, 400);
        var mixed = first.deepCopy();
        mixed.withArray("tickets").set(0, other.at("/tickets/0"));
        send("rerank", mixed, 403);
        var missing = first.deepCopy();
        missing.withArray("tickets").remove(2);
        send("rerank", missing, 403);
        var foreign = first.deepCopy();
        foreign.putArray("candidateIds").add("f".repeat(64));
        send("rerank", foreign, 403);
        var original = token;
        token = principal();
        send("rerank", first, 403);
        token = original;
        time.addAndGet(Duration.ofSeconds(21).toNanos());
        send("rerank", first, 403);
        assertEquals(0, sends.get());
    }

    private void moveUnmatchedSource() {
        assertEquals(0, db.getActiveConnections());
        assertDoesNotThrow(() -> {
            try (var c = db.getConnection(); var s = c.createStatement()) {
                assertEquals(1, s.executeUpdate("UPDATE jdi_job_v1 SET generation=generation+1 WHERE src='c'"));
            }
        });
    }

    @Test void rechecksEvenTheEmptyBatchBeforeAndAfterScoring() throws Exception {
        start(new CandidateTickets((q, hits) -> {
            sends.incrementAndGet();
            moveUnmatchedSource();
            return List.of(.1, .2);
        }, time::get));
        var stale = merge(request);
        var inflight = single(UUID.randomUUID().toString());
        send("rerank", inflight, 409);
        send("rerank", stale, 409);
        assertEquals(1, sends.get());
    }

    @Test void onlyTypedScoreFailuresAreEligibleForRecovery() throws Exception {
        start(new CandidateTickets((q, hits) -> {
            return switch (sends.incrementAndGet()) {
                case 1 -> List.of(.1);
                case 2 -> List.of(.1, Double.NaN);
                case 3 -> throw new HttpTimeoutException("test timeout");
                default -> throw new IOException("unknown network failure");
            };
        }, time::get));
        for (var error : List.of("RERANK_INVALID", "RERANK_INVALID", "RERANK_TIMEOUT", "SERVICE_UNAVAILABLE")) {
            var body = single(UUID.randomUUID().toString());
            assertEquals(error, send("rerank", body, 503).required("errorCode").textValue());
            send("rerank", body, 403);
        }
        assertEquals(4, sends.get());
    }

    @Test void loopbackProviderMapsShuffledScoresAndRejectsDuplicateIndices() throws Exception {
        var fake = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fake.createContext("/rerank", exchange -> {
            try (exchange) {
                sends.incrementAndGet();
                captured = JSON.readTree(exchange.getRequestBody());
                var bytes = upstream.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        fake.start();
        try {
            var base = URI.create("http://127.0.0.1:" + fake.getAddress().getPort());
            var endpoint = new JsonEndpoint(base, http, null, Duration.ofSeconds(3), 1);
            start(new CandidateTickets(new HttpReranker(endpoint, "fixture"), time::get));
            upstream = """
                    {"results":[{"index":1,"relevance_score":0.2},{"index":0,"relevance_score":0.9}]}
                    """;
            var result = send("rerank", merge(request), 200);
            assertEquals(List.of(.9, .2), JSON.convertValue(result.required("scores"), List.class));
            assertEquals(2, captured.required("top_n").intValue());
            assertEquals("evidence sample", captured.at("/documents/0").textValue());
            assertEquals("evidence evidence", captured.at("/documents/1").textValue());
            for (var invalid : List.of(upstream.replace("\"index\":1", "\"index\":0"),
                    "{\"results\":[]}", upstream.replace("0.9", "2.0"))) {
                upstream = invalid;
                var reply = send("rerank", single(UUID.randomUUID().toString()), 503);
                assertEquals("RERANK_INVALID", reply.required("errorCode").textValue());
            }
            assertEquals(4, sends.get());
        } finally {
            fake.stop(0);
        }
    }
}
