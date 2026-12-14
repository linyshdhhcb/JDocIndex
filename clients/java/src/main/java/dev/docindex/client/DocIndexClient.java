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
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.UUID;

/** Java 17+ collection-scoped HTTP client. No native parser, database or JVM preview features. */
public final class DocIndexClient {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final int maxResponseBytes;
    private final HttpClient transport;
    private final URI endpoint;
    private final String token;
    private final String collection;

    /**
     * Creates a client scoped to one collection.
     * @param endpoint HTTPS origin or loopback HTTP origin without a path
     * @param token bearer credential
     * @param collection collection name
     */
    public DocIndexClient(URI endpoint, String token, String collection) {
        this(endpoint, token, collection, 16 << 20);
    }

    /** Creates a client with a bounded response subscriber.
     * @param endpoint service origin
     * @param token bearer credential
     * @param collection collection name
     * @param maxResponseBytes response budget in bytes, up to 256 MiB
     */
    public DocIndexClient(URI endpoint, String token, String collection, int maxResponseBytes) {
        if (maxResponseBytes < 1 || maxResponseBytes > (256 << 20))
            throw new IllegalArgumentException("invalid response budget");
        this.maxResponseBytes = maxResponseBytes;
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

    /**
     * Creates the configured collection.
     * @return JSON response body
     * @throws Failure on a non-success HTTP status
     * @throws IOException on transport or decoding errors
     * @throws InterruptedException if the calling thread is interrupted
     */
    public JsonNode createCollection() throws IOException, InterruptedException {
        return send("POST", "collections", Map.of("name", collection), Map.of());
    }

    /**
     * Queues a document for indexing.
     * @param source stable source identity
     * @param filename original file name including extension
     * @param document raw document bytes
     * @param key idempotency key reused only for the same operation and payload
     * @return JSON response body
     * @throws Failure on a non-success HTTP status
     * @throws IOException on transport or decoding errors
     * @throws InterruptedException if the calling thread is interrupted
     */
    public JsonNode submit(String source, String filename, byte[] document, String key)
            throws IOException, InterruptedException {
        return send("POST", "index-jobs", document, Map.of("X-Source-Key", source, "X-Filename", filename,
                "Idempotency-Key", key));
    }

    /**
     * Reads the latest job state.
     * @param id job identifier
     * @return JSON response body
     * @throws Failure on a non-success HTTP status
     * @throws IOException on transport or decoding errors
     * @throws InterruptedException if the calling thread is interrupted
     */
    public JsonNode job(UUID id) throws IOException, InterruptedException {
        return send("GET", "jobs/" + id, null, Map.of());
    }

    /**
     * Records a decision against a specific report.
     * @param id job identifier
     * @param approve true to approve publication, false to reject
     * @param hash SHA-256 of the reviewed quality report
     * @param actor reviewer identity
     * @param reason recorded justification
     * @param key idempotency key reused only for the same operation and payload
     * @return JSON response body
     * @throws Failure on a non-success HTTP status
     * @throws IOException on transport or decoding errors
     * @throws InterruptedException if the calling thread is interrupted
     */
    public JsonNode review(UUID id, boolean approve, String hash, String actor, String reason, String key)
            throws IOException, InterruptedException {
        return send("POST", "jobs/" + id + "/review", Map.of("decision", approve ? "APPROVE" : "REJECT",
                "reportHash", hash, "actor", actor, "reason", reason), Map.of("Idempotency-Key", key));
    }

    /**
     * Requests a retry of a failed job.
     * @param id job identifier
     * @param key idempotency key reused only for the same operation and payload
     * @return JSON response body
     * @throws Failure on a non-success HTTP status
     * @throws IOException on transport or decoding errors
     * @throws InterruptedException if the calling thread is interrupted
     */
    public JsonNode retry(UUID id, String key) throws IOException, InterruptedException {
        return send("POST", "jobs/" + id + "/retry", null, Map.of("Idempotency-Key", key));
    }

    /**
     * Requests job cancellation.
     * @param id job identifier
     * @return JSON response body
     * @throws Failure on a non-success HTTP status
     * @throws IOException on transport or decoding errors
     * @throws InterruptedException if the calling thread is interrupted
     */
    public JsonNode cancel(UUID id) throws IOException, InterruptedException {
        return send("POST", "jobs/" + id + "/cancel", null, Map.of());
    }

    /**
     * Searches published content.
     * @param query retrieval text
     * @param limit maximum result count
     * @return JSON response body
     * @throws Failure on a non-success HTTP status
     * @throws IOException on transport or decoding errors
     * @throws InterruptedException if the calling thread is interrupted
     */
    public JsonNode search(String query, int limit) throws IOException, InterruptedException {
        return send("POST", "search", Map.of("collection", collection, "query", query, "limit", limit), Map.of());
    }

    /**
     * Removes a source from the collection.
     * @param source stable source identity
     * @param key idempotency key reused only for the same operation and payload
     * @return JSON response body
     * @throws Failure on a non-success HTTP status
     * @throws IOException on transport or decoding errors
     * @throws InterruptedException if the calling thread is interrupted
     */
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
        var result = transport.send(request.method(method, payload).build(), info -> bounded());
        if (result.statusCode() / 100 != 2) throw new Failure(result.statusCode());
        return JSON.readTree(result.body());
    }

    private HttpResponse.BodySubscriber<byte[]> bounded() {
        var delegate = HttpResponse.BodySubscribers.ofByteArray();
        return new HttpResponse.BodySubscriber<>() {
            private Flow.Subscription subscription;
            private int remaining = maxResponseBytes;
            public java.util.concurrent.CompletionStage<byte[]> getBody() { return delegate.getBody(); }
            public void onSubscribe(Flow.Subscription s) {
                subscription = s;
                delegate.onSubscribe(s);
            }
            public void onNext(List<ByteBuffer> data) {
                for (var part : data) {
                    if (part.remaining() > remaining) {
                        subscription.cancel();
                        delegate.onError(new IOException("response too large"));
                        return;
                    }
                    remaining -= part.remaining();
                }
                delegate.onNext(data);
            }
            public void onError(Throwable t) { delegate.onError(t); }
            public void onComplete() { delegate.onComplete(); }
        };
    }

    /** HTTP failure that omits credentials and response contents. */
    public static final class Failure extends IOException {
        /** Response code. */
        private final int status;
        private Failure(int status) {
            super("JDocIndex HTTP " + status);
            this.status = status;
        }
        /** Returns the HTTP failure status.
         * @return HTTP response status code
         */
        public int status() { return status; }
    }
}
