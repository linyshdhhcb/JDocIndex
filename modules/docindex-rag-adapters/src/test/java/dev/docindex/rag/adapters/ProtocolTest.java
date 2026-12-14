package dev.docindex.rag.adapters;

import dev.docindex.embedding.openai.OpenAiModels;
import dev.docindex.vector.elasticsearch.ElasticVectors;
import dev.docindex.vector.milvus.MilvusVectors;
import dev.docindex.vector.qdrant.QdrantVectors;
import dev.docindex.http.json.JsonEndpoint;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Fault injection only. RemoteStoreIT is the backend acceptance gate. */
class ProtocolTest {
    @Test void transientFailureStopsAtThreeAndPermanentFailureStopsImmediately() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals("/busy") ? 503 : 400, -1);
            }
        });
        server.start();
        try (var http = HttpClient.newHttpClient()) {
            var ep = new JsonEndpoint(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), http,
                    "test", Duration.ofSeconds(3), 1);
            for (var path : List.of("/busy", "/bad")) {
                assertThrows(IOException.class, () -> ep.call("GET", path, null, "Bearer"));
                assertEquals(path.equals("/busy") ? 3 : 4, ep.stats().attempts());
            }
            assertEquals(2, ep.stats().retries());
        } finally { server.stop(0); }
    }

    @Test void rejectsRedirectsTransientErrorsAndInvalidRows() throws Exception {
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                int n = calls.incrementAndGet();
                var body = switch (n) {
                    case 2 -> "{\"data\":[{\"index\":1,\"embedding\":[2]},{\"index\":0,\"embedding\":[1]}]}";
                    case 3 -> "{\"data\":[{\"index\":0,\"embedding\":[2]},{\"index\":0,\"embedding\":[1]}]}";
                    default -> "{\"code\":800,\"message\":\"sensitive\"}";
                };
                exchange.sendResponseHeaders(n == 1 ? 429 : n == 5 ? 302 : 200, body.length());
                exchange.getResponseBody().write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        });
        server.start();
        try (var http = HttpClient.newHttpClient()) {
            var ep = new JsonEndpoint(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), http,
                    "test", Duration.ofSeconds(3), 1);
            var model = OpenAiModels.open(ep, "test", "v1", 1, 2);
            var texts = List.of("red", "green");
            assertEquals(List.of(List.of(1f), List.of(2f)), model.embed(texts));
            assertThrows(IOException.class, () -> model.embed(texts));
            var name = "di_" + "a".repeat(32);
            var failure = assertThrows(IOException.class, () -> new MilvusVectors(ep, name, 1));
            assertFalse(failure.getMessage().contains("sensitive"));
            assertThrows(IOException.class, () -> new QdrantVectors(ep, name, 1));
            assertThrows(IOException.class, () -> new ElasticVectors(ep, name, 1));
            assertEquals(6, calls.get());
            assertEquals(6, ep.stats().attempts());
            assertEquals(1, ep.stats().retries());
            var secret = assertThrows(IllegalArgumentException.class, () -> new JsonEndpoint(
                    URI.create(ep.origin()), http, "sensitive\n", Duration.ofSeconds(1), 1));
            assertFalse(secret.getMessage().contains("sensitive"));
            var paced = new JsonEndpoint(URI.create(ep.origin()), http, null, Duration.ofMillis(500), 1, 1);
            paced.call("GET", "test", null, "Bearer");
            assertThrows(java.net.http.HttpTimeoutException.class, () -> paced.call("GET", "test", null, "Bearer"));
            assertEquals(1, paced.stats().rejected());
            assertThrows(IllegalArgumentException.class, () -> new JsonEndpoint(URI.create("http://example.org/"),
                    http, "secret", Duration.ofSeconds(2), 1));
        } finally {
            server.stop(0);
        }
    }
}
