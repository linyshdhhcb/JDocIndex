package dev.docindex.embedding.ollama;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OllamaEmbeddingClientTest {
    private static final String MODEL = "embeddinggemma:300m";
    private static final String DIGEST = "a".repeat(64);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AtomicReference<String> digest = new AtomicReference<>(DIGEST);
    private final AtomicReference<String> afterEmbedDigest = new AtomicReference<>();
    private final AtomicReference<String> response = new AtomicReference<>(reply("[[0.6,0.8]]"));
    private final AtomicReference<JsonNode> requestBody = new AtomicReference<>();
    private final AtomicInteger embedCalls = new AtomicInteger();
    private final AtomicInteger status = new AtomicInteger(200);
    private HttpServer server;
    private ExecutorService executor;

    @BeforeEach
    void serveLocalOllamaProtocol() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/api/tags", request -> respond(request, 200,
                "{\"models\":[{\"name\":\"" + MODEL + "\",\"digest\":\"" + digest.get() + "\"}]}"));
        server.createContext("/api/embed", request -> {
            try (var body = request.getRequestBody()) {
                requestBody.set(JSON.readTree(body));
            }
            embedCalls.incrementAndGet();
            String replacement = afterEmbedDigest.get();
            if (replacement != null) {
                digest.set(replacement);
            }
            respond(request, status.get(), response.get());
        });
        server.start();
    }

    @AfterEach
    void stopLocalServer() {
        if (server != null) {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void probesAndEmbedsARealHttpBatchWithoutTruncation() throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var client = client(http, Duration.ofSeconds(3), 4096);
            var profile = client.probe(MODEL);
            assertEquals(new OllamaEmbeddingClient.Profile(MODEL, DIGEST, 2), profile);
            response.set(reply("[[0.6,0.8],[1,0]]"));

            var vectors = client.embed(profile, List.of("设备说明", "持续校验"));
            assertEquals(List.of(List.of(0.6f, 0.8f), List.of(1.0f, 0.0f)), vectors);
            assertFalse(requestBody.get().get("truncate").asBoolean());
            assertEquals("设备说明", requestBody.get().get("input").get(0).asText());
            assertEquals(MODEL, requestBody.get().get("model").asText());
        }
    }

    @Test
    void rejectsDigestDriftBeforeAndAfterTheEmbeddingCall() throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var client = client(http, Duration.ofSeconds(3), 4096);
            var profile = client.probe(MODEL);
            digest.set("b".repeat(64));
            assertThrows(IOException.class, () -> client.embed(profile, List.of("text")));
            assertEquals(1, embedCalls.get());

            digest.set(DIGEST);
            afterEmbedDigest.set("c".repeat(64));
            var failure = assertThrows(IOException.class, () -> client.embed(profile, List.of("text")));
            assertEquals("Ollama model digest changed", failure.getMessage());
            assertEquals(2, embedCalls.get());
        }
    }

    @Test
    void rejectsWrongCountsDimensionsModelAndInvalidCoordinates() throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var client = client(http, Duration.ofSeconds(3), 4096);
            var profile = new OllamaEmbeddingClient.Profile(MODEL, DIGEST, 2);
            for (String vectors : List.of("[]", "[[1]]", "[[0,0]]", "[[1e90,1]]", "[[\"1\",1]]")) {
                response.set(reply(vectors));
                assertThrows(IOException.class, () -> client.embed(profile, List.of("text")), vectors);
            }
            response.set(reply("[[1,1]]").replace(MODEL, "other:latest"));
            assertThrows(IOException.class, () -> client.embed(profile, List.of("text")));
        }
    }

    @Test
    void rejectsOversizedBodiesAndPreservesTheHttpStatus() throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var client = client(http, Duration.ofSeconds(3), 512);
            var profile = client.probe(MODEL);
            response.set("x".repeat(8192));
            assertTrue(assertThrows(IOException.class, () -> client.embed(profile, List.of("text")))
                    .getMessage().contains("byte limit"));

            status.set(503);
            response.set("{\"error\":\"unavailable\"}");
            assertEquals(503, assertThrows(OllamaHttpException.class,
                    () -> client.embed(profile, List.of("text"))).statusCode());
        }
    }

    @Test
    void recognizesOnlyTheExplicitContextLengthRejection() throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var client = client(http, Duration.ofSeconds(3), 4096);
            var profile = client.probe(MODEL);
            status.set(400);
            for (String error : List.of("bad response", "{}", "{\"error\":\"unknown model\"}")) {
                response.set(error);
                assertFalse(assertThrows(OllamaHttpException.class, () -> client.embed(profile, List.of("x"))).inputTooLong());
            }
            response.set("{\"error\":\"input length exceeds maximum context length\"}");
            assertTrue(assertThrows(OllamaHttpException.class, () -> client.embed(profile, List.of("x"))).inputTooLong());
            status.set(503);
            assertFalse(assertThrows(OllamaHttpException.class, () -> client.embed(profile, List.of("x"))).inputTooLong());
        }
    }

    @Test
    void appliesTimeoutToTheBodyAfterHeadersArrive() throws Exception {
        server.createContext("/slow/api/tags", request -> {
            try (request) {
                request.sendResponseHeaders(200, 0);
                var output = request.getResponseBody();
                output.write('{');
                output.flush();
                Thread.sleep(Duration.ofSeconds(5));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
        });
        try (var http = HttpClient.newHttpClient()) {
            var client = new OllamaEmbeddingClient(endpoint().resolve("slow/"), http, Duration.ofSeconds(1), 4096, 4, 1);
            assertThrows(HttpTimeoutException.class, () -> client.probe(MODEL));
        }
    }

    private OllamaEmbeddingClient client(HttpClient http, Duration timeout, int maxBytes) {
        return new OllamaEmbeddingClient(endpoint(), http, timeout, maxBytes, 4, 1);
    }

    private URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static String reply(String vectors) {
        return "{\"model\":\"" + MODEL + "\",\"embeddings\":" + vectors + "}";
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, payload.length);
            exchange.getResponseBody().write(payload);
        }
    }
}
