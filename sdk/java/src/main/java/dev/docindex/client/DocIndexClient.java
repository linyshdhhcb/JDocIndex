package dev.docindex.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** Java 17+ collection-scoped HTTP client. No native parser, database or JVM preview features. */
public final class DocIndexClient {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient transport;
    private final URI endpoint;
    private final String token;
    private final String collection;

    public DocIndexClient(URI endpoint, String token, String collection) {
        if (endpoint.getHost() == null || endpoint.getRawUserInfo() != null || endpoint.getQuery() != null
                || endpoint.getFragment() != null || !endpoint.getPath().matches("/?")
                || !("https".equals(endpoint.getScheme()) || "http".equals(endpoint.getScheme())
                && java.util.Set.of("localhost", "127.0.0.1", "[::1]").contains(endpoint.getHost()))) {
            throw new IllegalArgumentException("Use an HTTPS origin or loopback HTTP");
        }
        this.endpoint = endpoint;
        this.token = header(token);
        this.collection = header(collection);
        transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private static String header(String value) {
        if (!value.matches("[ -~]{1,256}") || !value.equals(value.strip()) || value.isBlank()) {
            throw new IllegalArgumentException("Expected printable ASCII header");
        }
        return value;
    }

    public JsonNode createCollection() throws IOException, InterruptedException {
        return send("POST", "collections", Map.of("name", collection), Map.of());
    }

    public JsonNode submit(String source, String filename, byte[] document, String key)
            throws IOException, InterruptedException {
        return send("POST", "index-jobs", document, Map.of("X-Source-Key", source, "X-Filename", filename,
                "Idempotency-Key", key));
    }

    public JsonNode job(UUID id) throws IOException, InterruptedException {
        return send("GET", "jobs/" + id, null, Map.of());
    }

    public JsonNode review(UUID id, boolean approve, String hash, String actor, String reason, String key)
            throws IOException, InterruptedException {
        return send("POST", "jobs/" + id + "/review", Map.of("decision", approve ? "APPROVE" : "REJECT",
                "reportHash", hash, "actor", actor, "reason", reason), Map.of("Idempotency-Key", key));
    }

    public JsonNode retry(UUID id, String key) throws IOException, InterruptedException {
        return send("POST", "jobs/" + id + "/retry", null, Map.of("Idempotency-Key", key));
    }

    public JsonNode cancel(UUID id) throws IOException, InterruptedException {
        return send("POST", "jobs/" + id + "/cancel", null, Map.of());
    }

    public JsonNode search(String query, int limit) throws IOException, InterruptedException {
        return send("POST", "search", Map.of("collection", collection, "query", query, "limit", limit), Map.of());
    }

    public JsonNode delete(String source, String key) throws IOException, InterruptedException {
        String path = URLEncoder.encode(source, StandardCharsets.UTF_8).replace("+", "%20");
        if (source.isBlank() || path.equals(".") || path.equals("..")) throw new IllegalArgumentException("Invalid source");
        return send("DELETE", "sources/" + path, null, Map.of("Idempotency-Key", key));
    }

    private JsonNode send(String method, String path, Object body, Map<String, String> fields)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(endpoint.resolve("/v1/" + path)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + token).header("X-Collection", collection);
        fields.forEach((name, value) -> request.header(name, header(value)));
        var payload = HttpRequest.BodyPublishers.noBody();
        if (body != null) {
            request.header("Content-Type", body instanceof byte[] ? "application/octet-stream" : "application/json");
            payload = HttpRequest.BodyPublishers.ofByteArray(body instanceof byte[] data ? data : JSON.writeValueAsBytes(body));
        }
        var result = transport.send(request.method(method, payload).build(), HttpResponse.BodyHandlers.ofByteArray());
        if (result.statusCode() / 100 != 2) throw new Failure(result.statusCode());
        return JSON.readTree(result.body());
    }

    public static final class Failure extends IOException {
        private final int status;
        private Failure(int status) {
            super("JDocIndex HTTP " + status);
            this.status = status;
        }
        public int status() { return status; }
    }
}
