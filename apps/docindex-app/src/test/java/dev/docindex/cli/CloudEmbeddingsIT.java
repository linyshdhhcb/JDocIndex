package dev.docindex.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.docindex.app.JDocIndex;
import dev.docindex.app.jdbc.JdbcCatalog;
import dev.docindex.http.json.SiliconFlow;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CloudEmbeddingsIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INTERNAL = "https://backend:8443/api/v1/internal/rag/";
    private final Map<String, String> env = new HashMap<>();
    private final AtomicInteger requests = new AtomicInteger();
    private final JdbcDataSource db = new JdbcDataSource();
    private JDocIndex.Config config;
    private HttpServer server;
    private Recorder http;
    private volatile String outcome;

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        env.put("DOCINDEX_EMBEDDING_PROVIDER", "openai");
        env.put("DOCINDEX_EMBEDDING_MODEL", SiliconFlow.EMBEDDING);
        env.put("DOCINDEX_EMBEDDING_URL", SiliconFlow.BASE);
        env.put("DOCINDEX_EMBEDDING_REVISION", "synthetic-r1");
        env.put("DOCINDEX_EMBEDDING_DIMENSIONS", "2");
        env.put("DOCINDEX_SILICONFLOW_ENABLED", "true");
        env.put("DOCINDEX_EMBEDDING_KEY", UUID.randomUUID().toString());
        env.put("DOCINDEX_EMBEDDING_CREDENTIAL_GROUP", "lab");
        env.put("DOCINDEX_EMBEDDING_CREDENTIAL_VERSION", "1");
        env.put("DOCINDEX_EMBEDDING_PERMIT_ID", UUID.randomUUID().toString());
        env.put("RAG_SERVICE_TOKEN", UUID.randomUUID().toString());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::capture);
        server.start();
        http = new Recorder(server.getAddress().getPort());
        db.setURL("jdbc:h2:file:" + root.resolve("index"));
        JDocIndex.migrate(db);
        config = new JDocIndex.Config("lab", root, URI.create("http://localhost"), SiliconFlow.EMBEDDING,
                JDocIndex.Options.defaults());
    }

    private void capture(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            var body = JSON.readTree(exchange.getRequestBody());
            String id = body.path("attemptId").asText();
            var reply = switch (exchange.getRequestURI().getPath()) {
                case "/api/v1/internal/rag/reservations" ->
                        Map.of("attemptId", id, "expiresAtEpochMs", body.get("deadlineEpochMs").asLong());
                case "/api/v1/internal/rag/settlements" -> {
                    outcome = body.get("outcome").asText();
                    yield Map.of("attemptId", id, "usable", "SUCCESS".equals(outcome));
                }
                case "/v1/embeddings" -> {
                    if (body.size() != 3 || body.path("input").size() != 1
                            || !SiliconFlow.PROBE.equals(body.at("/input/0").asText())) {
                        throw new IOException("unexpected synthetic payload");
                    }
                    yield Map.of("data", List.of(Map.of("index", 0, "embedding", List.of(1, 2))));
                }
                default -> throw new AssertionError();
            };
            byte[] result = JSON.writeValueAsBytes(reply);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, result.length);
            exchange.getResponseBody().write(result);
        }
    }

    @AfterEach void close() {
        server.stop(0);
        http.client.close();
    }

    @Test void explicitProbeThenReadOnlyRestartWithoutCredentials() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> IndexCommands.binding(http, env));
        var initial = CloudEmbeddings.open(http, env, true);
        assertEquals(0, requests.get());
        var profile = new JdbcCatalog(db, config, initial).create("demo");
        assertEquals("SUCCESS", outcome);
        assertEquals(3, requests.get());
        env.put("DOCINDEX_EMBEDDING_PROFILE_HASH", profile.profileHash());
        env.put("DOCINDEX_SILICONFLOW_ENABLED", "false");
        env.remove("DOCINDEX_EMBEDDING_KEY");
        env.remove("DOCINDEX_EMBEDDING_PERMIT_ID");
        env.remove("RAG_SERVICE_TOKEN");
        var reader = IndexCommands.binding(http, env);
        var reopened = new JdbcCatalog(db, config, reader);
        assertEquals(profile, reopened.reopen("demo"));
        assertEquals(profile, reopened.create("demo"));
        assertThrows(IOException.class, () -> reopened.create("missing"));
        assertThrows(SecurityException.class, () -> reopened.submit("demo", "private", "key", "example.txt",
                () -> fail("must not open a document")));
        assertThrows(SecurityException.class, reopened::dispatch);
        var encoder = reader.portable(reader.bind(profile));
        assertThrows(SecurityException.class, () -> encoder.embed(List.of("synthetic unapproved query")));
        env.put("DOCINDEX_EMBEDDING_REVISION", "other");
        assertThrows(IllegalArgumentException.class, () -> IndexCommands.binding(http, env));
        assertEquals(3, requests.get());
    }

    @Test void dimensionMismatchSettlesAsFailureWithoutCreatingACollection() throws Exception {
        env.put("DOCINDEX_EMBEDDING_DIMENSIONS", "3");
        var catalog = new JdbcCatalog(db, config, CloudEmbeddings.open(http, env, true));
        assertThrows(IOException.class, () -> catalog.create("demo"));
        assertEquals("FAILURE", outcome);
        assertThrows(IllegalArgumentException.class, () -> catalog.reopen("demo"));
        assertEquals(3, requests.get());
    }

    @Test void noUnapprovedProbeEvenForMisconfiguredBatches() {
        for (String batch : List.of("0", "-1", "100", "x")) {
            env.put("DOCINDEX_EMBEDDING_BATCH", batch);
            assertThrows(IllegalArgumentException.class, () -> CloudEmbeddings.open(http, env, true));
        }
        env.put("DOCINDEX_EMBEDDING_BATCH", "16");
        env.put("DOCINDEX_EVIDENCE_PROFILE", "structured-v1");
        assertThrows(IllegalArgumentException.class, () -> CloudEmbeddings.open(http, env, true));
        env.remove("DOCINDEX_EVIDENCE_PROFILE");
        env.remove("DOCINDEX_EMBEDDING_PERMIT_ID");
        assertThrows(IllegalArgumentException.class, () -> CloudEmbeddings.open(http, env, true));
        assertEquals(0, requests.get());
    }

    private static final class Recorder extends HttpClient {
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        private final URI local;

        Recorder(int port) { local = URI.create("http://127.0.0.1:" + port); }

        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest original, HttpResponse.BodyHandler<T> handler) {
            assertTrue(Set.of(INTERNAL + "reservations", INTERNAL + "settlements",
                    SiliconFlow.BASE + "embeddings").contains(original.uri().toString()));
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
