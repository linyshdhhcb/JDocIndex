package dev.docindex.rag.adapters;

import dev.docindex.rag.jdbc.RagApiKeys;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import dev.docindex.rag.SearchPort;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Mount under /retrieval behind a TLS terminator with read and request deadlines. */
public final class DifyKnowledge implements HttpHandler {
    private final String knowledgeId;
    private final java.util.function.Function<String, SearchPort> authenticate;
    private final Semaphore permits;

    public DifyKnowledge(String knowledgeId, String token, SearchPort port, int concurrency) {
        if (knowledgeId.isBlank() || token.isBlank() || concurrency < 1) throw new IllegalArgumentException();
        this.knowledgeId = knowledgeId;
        var bearer = ("Bearer " + token).getBytes(UTF_8);
        Objects.requireNonNull(port);
        authenticate = value -> {
            if (!MessageDigest.isEqual(bearer, value.getBytes(UTF_8))) throw new SecurityException();
            return port;
        };
        permits = new Semaphore(concurrency);
    }

    /** The knowledge ID is a public route alias. Only the credential selects tenant and collection. */
    public DifyKnowledge(String knowledgeId, RagApiKeys keys, int concurrency) {
        if (knowledgeId.isBlank() || concurrency < 1) throw new IllegalArgumentException();
        this.knowledgeId = knowledgeId;
        Objects.requireNonNull(keys);
        authenticate = value -> keys.authenticate(value.substring(7));
        permits = new Semaphore(concurrency);
    }

    public DifyKnowledge(String knowledgeId, JdbcRagKeys keys, int concurrency) {
        if (knowledgeId.isBlank() || concurrency < 1) throw new IllegalArgumentException();
        this.knowledgeId = knowledgeId;
        Objects.requireNonNull(keys);
        authenticate = value -> keys.authenticate(value.substring(7));
        permits = new Semaphore(concurrency);
    }

    private record Response(int status, Object body) {}
    private static Response error(int status, int code, String message) {
        return new Response(status, Map.of("error_code", code, "error_msg", message));
    }

    @Override public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            Response response;
            if (!permits.tryAcquire()) {
                response = error(429, 3001, "Busy");
            } else {
                try {
                    response = retrieve(exchange);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    response = error(503, 3002, "Interrupted");
                } catch (SecurityException denied) {
                    response = error(401, 1002, "Unauthorized");
                } catch (IOException | RuntimeException e) {
                    response = error(503, 3003, "Retrieval unavailable");
                } finally {
                    permits.release();
                }
            }
            var bytes = AdapterJson.JSON.writeValueAsBytes(response.body);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(response.status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private Response retrieve(HttpExchange exchange) throws IOException, InterruptedException {
        if (!"/retrieval".equals(exchange.getRequestURI().getRawPath())) return error(404, 2001, "Not found");
        if (!"POST".equals(exchange.getRequestMethod())) return error(405, 3004, "POST required");
        var auth = exchange.getRequestHeaders().getOrDefault("Authorization", List.of());
        if (auth.size() != 1 || !auth.getFirst().startsWith("Bearer ")) return error(401, 1001, "Bearer required");
        var port = authenticate.apply(auth.getFirst());
        var body = exchange.getRequestBody().readNBytes(65537);
        if (body.length > 65536) return error(413, 3005, "Request too large");
        // Older clients probe with an empty POST. Never run a query for a registration probe.
        if (body.length == 0) return new Response(200, Map.of("records", List.of()));
        JsonNode input;
        try {
            input = AdapterJson.JSON.readTree(body);
        } catch (IOException e) {
            return error(400, 3006, "Invalid JSON");
        }
        String requestedId = input.path("knowledge_id").textValue();
        var query = input.path("query").textValue();
        var settings = input.path("retrieval_setting");
        var k = settings.path("top_k");
        var threshold = settings.path("score_threshold");
        // Dify's gateway checks the endpoint before assigning a knowledge ID.
        if ("".equals(requestedId) && "".equals(query) && k.isIntegralNumber() && k.canConvertToInt()
                && k.intValue() == 1 && threshold.isNumber() && threshold.doubleValue() == 0
                && !input.hasNonNull("metadata_condition")) {
            return new Response(200, Map.of("records", List.of()));
        }
        if (!knowledgeId.equals(requestedId)) return error(404, 2001, "Not found");
        if (query == null || query.isBlank() || query.length() > 8192 || !k.isIntegralNumber()
                || !k.canConvertToInt() || k.intValue() < 1 || k.intValue() > 100 || !threshold.isNumber()
                || !(threshold.doubleValue() >= 0 && threshold.doubleValue() <= 1)) {
            return error(400, 3007, "Invalid retrieval settings");
        }
        if (input.hasNonNull("metadata_condition")) return error(400, 3008, "Unsupported metadata filter");
        var records = port.search(query, k.intValue()).stream()
                .filter(hit -> hit.score() >= threshold.doubleValue()).limit(k.intValue()).map(hit -> {
                    var p = hit.passage();
                    if (hit.score() > 1) throw new IllegalArgumentException("unnormalized score");
                    return Map.of("title", p.source(), "content", p.text(), "score", hit.score(),
                            "metadata", Map.of("chunk_id", p.id(), "revision", p.revision(),
                                    "start", p.span().start(), "end", p.span().end()));
                }).toList();
        return new Response(200, Map.of("records", records));
    }
}
