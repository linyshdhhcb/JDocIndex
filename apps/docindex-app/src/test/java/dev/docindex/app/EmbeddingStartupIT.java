package dev.docindex.app;

import com.sun.net.httpserver.HttpServer;
import dev.docindex.app.jdbc.JdbcCatalog;
import dev.docindex.cli.IndexCommands;
import dev.docindex.server.IndexHttpServer;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddingStartupIT {
    private static final String PLAN = """
            {"collection":"docs","query":"观察表","limit":2,"lexical":1,"vector":1,"sources":["a"]}
            """;
    @TempDir Path root;
    private final JdbcDataSource db = new JdbcDataSource();
    private final String key = UUID.randomUUID().toString();
    private final AtomicInteger requests = new AtomicInteger();
    private final Map<String, String> env = new HashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private JDocIndex.Config config;
    private HttpServer endpoint;
    private volatile int status = 200;
    private volatile String reply = "{\"data\":[{\"index\":0,\"embedding\":[1,2]}]}";

    @BeforeEach void start() throws Exception {
        endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/v1/embeddings", x -> {
            try (x) {
                x.getRequestBody().readAllBytes();
                requests.incrementAndGet();
                var bytes = reply.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(status, bytes.length);
                x.getResponseBody().write(bytes);
            }
        });
        endpoint.start();
        db.setURL("jdbc:h2:file:" + root.resolve("index"));
        JDocIndex.migrate(db);
        String address = "http://127.0.0.1:" + endpoint.getAddress().getPort() + "/v1";
        env.putAll(Map.of("DOCINDEX_EMBEDDING_PROVIDER", "openai", "DOCINDEX_EMBEDDING_MODEL", "synthetic",
                "DOCINDEX_EMBEDDING_URL", address, "DOCINDEX_EMBEDDING_REVISION", "r1",
                "DOCINDEX_EMBEDDING_DIMENSIONS", "2", "DOCINDEX_EMBEDDING_BATCH", "3"));
        config = new JDocIndex.Config("lab", root, URI.create(address), "synthetic", JDocIndex.Options.defaults());
    }

    @AfterEach void stop() {
        if (endpoint != null) endpoint.stop(0);
        http.close();
    }

    private JdbcCatalog catalog() {
        return new JdbcCatalog(db, config, IndexCommands.binding(http, env));
    }

    @Test void repeatedH2CreationChecksTheExistingProfileWithoutProbing() throws Exception {
        var version = catalog().create("docs");
        assertEquals(1, requests.get());
        env.put("DOCINDEX_EMBEDDING_KEY", UUID.randomUUID().toString());
        assertEquals(version, catalog().create("docs"));
        assertEquals(version, catalog().reopen("docs"));
        assertThrows(IllegalArgumentException.class, () -> catalog().reopen("missing"));
        var binding = IndexCommands.binding(http, env);
        assertEquals(3, binding.portable(binding.bind(version)).batchSize());
        for (String invalid : List.of("0", "-1", "17", "oversized")) {
            env.put("DOCINDEX_EMBEDDING_BATCH", invalid);
            assertThrows(IllegalArgumentException.class, this::catalog);
        }
        env.put("DOCINDEX_EMBEDDING_BATCH", "1");
        env.put("DOCINDEX_EMBEDDING_DIMENSIONS", "3");
        assertThrows(IllegalArgumentException.class, () -> catalog().create("docs"));
        env.put("DOCINDEX_EMBEDDING_DIMENSIONS", "2");
        env.put("DOCINDEX_EMBEDDING_REVISION", "r2");
        assertThrows(IllegalArgumentException.class, () -> catalog().reopen("docs"));
        assertEquals(1, requests.get());
    }

    private void seed() throws Exception {
        var catalog = catalog();
        catalog.create("docs");
        var id = catalog.submit("docs", "a", "put", "sample.txt",
                () -> new java.io.ByteArrayInputStream("观察表标记为甲。".getBytes(StandardCharsets.UTF_8))).jobId();
        assertTrue(catalog.dispatch());
        var pending = catalog.info(id);
        assertEquals("REVIEW_REQUIRED", pending.status());
        catalog.review(id, pending.qualityReportSha256(), "expert", "review", true, "synthetic");
        assertTrue(catalog.dispatch());
        assertTrue(catalog.info(id).active());
    }

    private HttpResponse<String> call(IndexHttpServer api, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + api.port() + "/v1/" + path))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + key)
                .timeout(Duration.ofSeconds(8)).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test void disconnectedRestartAndLexicalSearchDoNotNeedAProvider() throws Exception {
        seed();
        int before = requests.get();
        endpoint.stop(0);
        endpoint = null;
        try (var index = JDocIndex.openBound(config, db, IndexCommands.binding(http, env));
             var api = new IndexHttpServer(index, 0, key, "127.0.0.1")) {
            assertEquals(catalog().reopen("docs"), index.createCollection("docs"));
            api.start();
            var lexical = call(api, "search/advanced", PLAN.replace("\"vector\":1", "\"vector\":0"));
            assertEquals(200, lexical.statusCode());
            assertTrue(lexical.body().contains("观察表标记为甲"));
            assertEquals(before, requests.get());
            assertFailure(call(api, "search/advanced", PLAN), "SERVICE_UNAVAILABLE");
        }
    }

    @Test void classifyOnlyAnIdentifiedVectorDependencyOnSearch() throws Exception {
        seed();
        try (var index = JDocIndex.openBound(config, db, IndexCommands.binding(http, env));
             var api = new IndexHttpServer(index, 0, key, "127.0.0.1")) {
            api.start();
            assertEquals(200, call(api, "search/advanced", PLAN).statusCode());
            reply = "{\"message\":\"untrusted text\"}";
            assertFailure(call(api, "search/advanced", PLAN), "SERVICE_UNAVAILABLE");
            for (int error : List.of(401, 402, 429, 500)) {
                status = error;
                assertFailure(call(api, "search/advanced", PLAN), "SERVICE_UNAVAILABLE");
            }
            status = 503;
            assertFailure(call(api, "search/advanced", PLAN), "VECTOR_UNAVAILABLE");
            assertFailure(call(api, "collections", "{\"name\":\"another\"}"), "SERVICE_UNAVAILABLE");
        }
    }

    private static void assertFailure(HttpResponse<String> response, String code) {
        assertEquals(503, response.statusCode());
        assertEquals("{\"errorCode\":\"" + code + "\"}", response.body());
    }
}
