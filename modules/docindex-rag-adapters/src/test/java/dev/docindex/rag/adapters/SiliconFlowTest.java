package dev.docindex.rag.adapters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.docindex.embedding.openai.OpenAiModels;
import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.http.json.SiliconFlow;
import dev.docindex.http.json.SiliconFlow.*;
import dev.docindex.rag.*;
import dev.docindex.rerank.http.HttpReranker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class SiliconFlowTest {
    private static final String EMBED = "{\"usage\":{\"total_tokens\":7},\"data\":[{\"index\":0,\"embedding\":[1,2]}]}";
    private static final String INTERNAL = "https://backend:8443/api/v1/internal/rag/";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Map<String, String> env = new HashMap<>();
    private final List<JsonNode> reservations = new CopyOnWriteArrayList<>();
    private final List<JsonNode> receipts = new CopyOnWriteArrayList<>();
    private final List<byte[]> sent = new CopyOnWriteArrayList<>();
    private final Queue<Integer> statuses = new ConcurrentLinkedQueue<>();
    private volatile String output = EMBED;
    private volatile boolean usable = true;
    private volatile boolean bind = true;
    private volatile boolean allow = true;
    private volatile boolean expire;
    private volatile int pause;
    private volatile String contentType = "application/json";
    private HttpServer server;
    private LocalClient transport;

    @BeforeEach void start() throws Exception {
        env.put("DOCINDEX_SILICONFLOW_ENABLED", "true");
        env.put("RAG_SERVICE_TOKEN", UUID.randomUUID().toString());
        for (Role role : Role.values()) {
            env.put("DOCINDEX_" + role + "_URL", "https://api.siliconflow.cn/v1");
            env.put("DOCINDEX_" + role + "_MODEL", role == Role.EMBEDDING ? SiliconFlow.EMBEDDING : SiliconFlow.RERANK);
            env.put("DOCINDEX_" + role + "_KEY", UUID.randomUUID().toString());
            env.put("DOCINDEX_" + role + "_CREDENTIAL_GROUP", "shared_1");
            env.put("DOCINDEX_" + role + "_CREDENTIAL_VERSION", "3");
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/", this::capture);
        server.start();
        transport = new LocalClient(server.getAddress().getPort());
    }

    @AfterEach void close() {
        server.stop(0);
        transport.client.close();
    }

    private SiliconFlow cloud() {
        return new SiliconFlow(transport, env, Instant.now().plusSeconds(10), UUID::randomUUID);
    }

    private void capture(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            var body = JSON.readTree(bytes);
            String path = exchange.getRequestURI().getPath();
            String modelKey = path.equals("/v1/embeddings") ? "DOCINDEX_EMBEDDING_KEY" : "DOCINDEX_RERANK_KEY";
            String key = env.get(path.startsWith("/api/") ? "RAG_SERVICE_TOKEN" : modelKey);
            if (!("Bearer " + key).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                    || !"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            var id = bind ? body.path("attemptId").asText() : UUID.randomUUID().toString();
            int status = 200;
            String reply;
            String type = "application/json";
            if (path.endsWith("/reservations")) {
                reservations.add(body);
                status = allow ? 200 : 403;
                long expiry = expire ? Long.MIN_VALUE : body.path("deadlineEpochMs").asLong();
                reply = JSON.writeValueAsString(Map.of("attemptId", id, "expiresAtEpochMs", expiry));
            } else if (path.endsWith("/settlements")) {
                receipts.add(body);
                boolean success = body.path("outcome").asText().equals("SUCCESS");
                reply = JSON.writeValueAsString(Map.of("attemptId", id, "usable", success && usable));
            } else {
                sent.add(bytes);
                var code = statuses.poll();
                status = code == null ? 200 : code;
                reply = output;
                type = contentType;
                if (status == 302) exchange.getResponseHeaders().add("Location", "/forbidden");
                if (pause > 0) {
                    try { Thread.sleep(pause); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
            }
            byte[] response = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    @Test void noUnguardedCompatibilityPath() throws Exception {
        for (String address : List.of("https://api.siliconflow.cn/v1", "https://API.SILICONFLOW.CN.:443/",
                "https://api.siliconflow.cn:8443/v1")) {
            assertThrows(IllegalArgumentException.class, () -> new JsonEndpoint(URI.create(address), transport,
                    "synthetic", Duration.ofSeconds(1), 1));
        }
        var other = new JsonEndpoint(URI.create("https://example.invalid/v1"), transport, "synthetic",
                Duration.ofSeconds(1), 1);
        assertThrows(IllegalArgumentException.class, () -> OpenAiModels.open(other, SiliconFlow.EMBEDDING, "rev", 2, 1));
        assertThrows(IllegalArgumentException.class, () -> new HttpReranker(other, SiliconFlow.RERANK));
        for (var change : Map.of("DOCINDEX_SILICONFLOW_ENABLED", "false",
                "DOCINDEX_RERANK_URL", "https://api.siliconflow.cn:444/v1",
                "DOCINDEX_EMBEDDING_MODEL", "arbitrary", "RAG_SERVICE_TOKEN", env.get("DOCINDEX_EMBEDDING_KEY"),
                "DOCINDEX_EMBEDDING_CREDENTIAL_VERSION", "0", "DOCINDEX_RERANK_CREDENTIAL_GROUP", "a b",
                "INDEX_TOKEN", env.get("RAG_SERVICE_TOKEN")).entrySet()) {
            var old = env.put(change.getKey(), change.getValue());
            assertThrows(IllegalArgumentException.class, this::cloud);
            if (old == null) env.remove(change.getKey());
            else env.put(change.getKey(), old);
        }
        assertThrows(Failure.class, () -> cloud().rerank(" ", List.of("a")));
        assertThrows(Failure.class, () -> cloud().rerank("a", List.of()));
        assertTrue(reservations.isEmpty());
        assertTrue(sent.isEmpty());
    }

    @Test void fixedProjectionAndStrictIndexRemapping() throws Exception {
        var endpoint = cloud();
        assertEquals(2, endpoint.probeDimensions());
        assertEquals("{\"model\":\"Qwen/Qwen3-VL-Embedding-8B\",\"input\":[\"合成测试：核对育苗表。\"],\"encoding_format\":\"float\"}",
                new String(sent.getFirst(), StandardCharsets.UTF_8));
        output = "{\"data\":[{\"index\":1,\"embedding\":[0,3]},{\"index\":0,\"embedding\":[1,0]}]}";
        var model = OpenAiModels.siliconFlow(endpoint, "r1", 2, 2);
        assertEquals(List.of(List.of(1f, 0f), List.of(0f, 3f)), model.embed(List.of("甲", "乙")));
        output = "{\"results\":[{\"index\":1,\"relevance_score\":0.2},{\"index\":0,\"relevance_score\":1}]}";
        var candidates = List.of("育苗表标记为甲。", "采收表标记为乙。").stream().map(text ->
                new Retrieval.Hit(new Passage(UUID.randomUUID(), "private-label", 1,
                        new ChunkStrategy.Span(0, text.length()), text), 0.1)).toList();
        assertEquals(List.of(1d, .2d), HttpReranker.siliconFlow(endpoint).score(SiliconFlow.PROBE, candidates));
        assertEquals("{\"model\":\"Qwen/Qwen3-VL-Reranker-8B\",\"query\":\"合成测试：核对育苗表。\","
                + "\"documents\":[\"育苗表标记为甲。\",\"采收表标记为乙。\"],\"top_n\":2,\"return_documents\":false}",
                new String(sent.getLast(), StandardCharsets.UTF_8));
        assertEquals("9330084a3f66cd52651314979edc91b864943aa364b49902e6a0c22100199667",
                reservations.getFirst().path("bodySha256").asText());
        assertEquals("c38ec8f2e2cb1567f16c8079972a65e191c64184d534d2779be571365d7cad40",
                reservations.getLast().path("bodySha256").asText());
        assertEquals(3, receipts.size());
        assertEquals(7, receipts.getFirst().path("totalTokens").asInt());
        assertTrue(receipts.getLast().path("totalTokens").isNull());
        for (int i = 0; i < sent.size(); i++) {
            var reservation = reservations.get(i);
            var receipt = receipts.get(i);
            assertEquals(8, reservation.size());
            assertEquals("shared_1", reservation.path("credentialGroup").asText());
            assertEquals(3, reservation.path("credentialVersion").asInt());
            assertEquals(i == 2 ? "RERANK" : "EMBEDDING", reservation.path("role").asText());
            assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sent.get(i))),
                    reservation.path("bodySha256").asText());
            assertEquals(reservation.get("attemptId"), receipt.get("attemptId"));
            assertEquals(reservation.get("requestId"), receipt.get("requestId"));
            assertEquals("SUCCESS", receipt.path("outcome").asText());
        }
    }

    @Test void unavailableMismatchedAndRevokedPermissions() throws Exception {
        allow = false;
        assertEquals(Reason.DENIED, assertThrows(Failure.class, cloud()::probeDimensions).reason());
        allow = true;
        bind = false;
        assertThrows(Failure.class, cloud()::probeDimensions);
        bind = true;
        expire = true;
        assertThrows(Failure.class, cloud()::probeDimensions);
        expire = false;
        assertTrue(sent.isEmpty());
        usable = false;
        assertEquals(Reason.DENIED, assertThrows(Failure.class, cloud()::probeDimensions).reason());
        assertEquals(1, sent.size());
        assertEquals(200, receipts.getLast().path("httpStatus").asInt());
        statuses.add(429);
        var permits = new ArrayDeque<>(List.of(UUID.randomUUID()));
        var last = new SiliconFlow(transport, env, Instant.now().plusSeconds(3), permits::poll);
        assertEquals(Reason.RATE_LIMIT, assertThrows(Failure.class, last::probeDimensions).reason());
        assertEquals(2, sent.size());
    }

    @Test void explicitRateLimitOnlyWithFreshPermissions() throws Exception {
        statuses.add(429);
        assertEquals(2, cloud().probeDimensions());
        assertEquals(2, reservations.size());
        for (String key : List.of("attemptId", "requestId")) {
            assertNotEquals(reservations.getFirst().get(key), reservations.getLast().get(key));
        }
        assertEquals("FAILURE", receipts.getFirst().path("outcome").asText());
        statuses.addAll(List.of(429, 429));
        assertEquals(Reason.RATE_LIMIT, assertThrows(Failure.class, cloud()::probeDimensions).reason());
        UUID id = UUID.randomUUID();
        var reused = new SiliconFlow(transport, env, Instant.now().plusSeconds(3), () -> id);
        statuses.add(429);
        assertEquals(Reason.DENIED, assertThrows(Failure.class, reused::probeDimensions).reason());
        assertEquals(5, sent.size());
        for (var entry : Map.of(401, Reason.CREDENTIAL, 403, Reason.CREDENTIAL, 402, Reason.QUOTA,
                503, Reason.SERVICE, 400, Reason.BAD_REQUEST, 302, Reason.BAD_REQUEST).entrySet()) {
            int before = sent.size();
            statuses.add(entry.getKey());
            assertEquals(entry.getValue(), assertThrows(Failure.class, cloud()::probeDimensions).reason());
            assertEquals(before + 1, sent.size());
            assertEquals(entry.getKey(), receipts.getLast().path("httpStatus").intValue());
        }
    }

    @Test void malformedBodiesCannotBeSettledAsSuccess() {
        for (String broken : List.of("private-response", EMBED + "{}", EMBED.replace("[1,2]", "[0,0]"),
                EMBED.replace("[1,2]", "[1e999,2]"), EMBED.replace("[1,2]", "[1]"), EMBED.replace("[1,2]", "[1,true]"),
                EMBED.replace("\"index\":0", "\"index\":1"), EMBED.replace("\"index\":0", "\"index\":1,\"index\":0"),
                "{\"data\":[]}", "{\"model\":\"other\",\"data\":[{\"index\":0,\"embedding\":[1,2]}]}")) {
            output = broken;
            var denied = assertThrows(Failure.class, () -> cloud().embed(List.of("测试"), 2));
            assertEquals(Reason.FORMAT, denied.reason());
            assertFalse(denied.getMessage().contains("private-response"));
            assertNull(denied.getCause());
        }
        for (String row : List.of("{\"index\":0,\"relevance_score\":1.1}", "{\"index\":0,\"relevance_score\":-1}",
                "{\"index\":0,\"relevance_score\":\"0.5\"}", "{\"index\":2,\"relevance_score\":1}", "{}")) {
            output = "{\"results\":[" + row + "]}";
            assertEquals(Reason.FORMAT, assertThrows(Failure.class, () -> cloud().rerank("测试", List.of("甲"))).reason());
        }
        output = "{\"results\":[{\"index\":0,\"relevance_score\":0},{\"index\":0,\"relevance_score\":1}]}";
        assertThrows(Failure.class, () -> cloud().rerank("问", List.of("甲", "乙")));
        output = "x".repeat(262145);
        assertThrows(Failure.class, () -> cloud().rerank("问", List.of("甲")));
        output = EMBED;
        contentType = "text/plain";
        assertThrows(Failure.class, cloud()::probeDimensions);
        assertEquals(sent.size(), receipts.size());
        assertTrue(receipts.stream().allMatch(row -> row.path("outcome").asText().equals("FAILURE")));
    }

    @Test void onlyPositiveRecordedUsageAndFreshPermissionsCanBeConsumed() throws Exception {
        for (String usage : List.of("0", "-1", "0.5", "null", "9223372036854775808")) {
            output = EMBED.replace("tokens\":7", "tokens\":" + usage);
            assertEquals(2, cloud().probeDimensions());
            assertTrue(receipts.getLast().path("totalTokens").isNull());
        }
        var previous = sent.size();
        var unavailable = new SiliconFlow(transport, env, Instant.now().plusSeconds(3), () -> {
            throw new IllegalStateException("private-detail");
        });
        var failure = assertThrows(Failure.class, unavailable::probeDimensions);
        assertEquals(Reason.DENIED, failure.reason());
        assertNull(failure.getCause());
        assertEquals(previous, sent.size());
    }

    @Test void timeoutKeepsUnknownUsageWithoutReplay() {
        pause = 2000;
        var endpoint = new SiliconFlow(transport, env, Instant.now().plusSeconds(1), UUID::randomUUID);
        assertEquals(Reason.TIMEOUT, assertThrows(Failure.class, endpoint::probeDimensions).reason());
        assertEquals(1, sent.size());
        assertEquals(0, receipts.getFirst().path("httpStatus").asInt(-1));
        assertTrue(receipts.getFirst().path("totalTokens").isNull());
    }

    /** Only this test transport translates the fixed HTTPS addresses into a loopback recording server. */
    private static final class LocalClient extends HttpClient {
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        private final URI local;

        LocalClient(int port) { local = URI.create("http://127.0.0.1:" + port); }

        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest original, HttpResponse.BodyHandler<T> handler) {
            assertTrue(Set.of(INTERNAL + "reservations", INTERNAL + "settlements", SiliconFlow.BASE + "embeddings",
                    SiliconFlow.BASE + "rerank").contains(original.uri().toString()));
            var copy = HttpRequest.newBuilder(original, (k, v) -> true).uri(local.resolve(original.uri().getPath()));
            return client.sendAsync(copy.build(), handler);
        }
        public Optional<CookieHandler> cookieHandler() { return Optional.empty(); }
        public Optional<Duration> connectTimeout() { return client.connectTimeout(); }
        public Redirect followRedirects() { return Redirect.NEVER; }
        public Optional<ProxySelector> proxy() { return Optional.empty(); }
        public SSLContext sslContext() { return client.sslContext(); }
        public SSLParameters sslParameters() { return client.sslParameters(); }
        public Optional<Authenticator> authenticator() { return Optional.empty(); }
        public Version version() { return client.version(); }
        public Optional<Executor> executor() { return Optional.empty(); }
        public <T> HttpResponse<T> send(HttpRequest r, HttpResponse.BodyHandler<T> h) { throw new AssertionError(); }
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest r, HttpResponse.BodyHandler<T> h,
                HttpResponse.PushPromiseHandler<T> p) { throw new AssertionError(); }
    }
}
