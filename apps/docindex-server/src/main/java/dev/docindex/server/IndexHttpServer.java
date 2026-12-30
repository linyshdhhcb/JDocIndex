package dev.docindex.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.docindex.api.InputTooLargeException;
import dev.docindex.app.JDocIndex;
import dev.docindex.task.TaskStore.SearchHit;
import java.util.ArrayList;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Loopback by default. Container port forwarding requires an explicit wildcard bind. */
public final class IndexHttpServer implements AutoCloseable {
    public record Hit(String chunkId, String sourceKey, long generation, int ordinal, String content,
                       JsonNode provenance, double cosineDistance) {
    }

    public static List<Hit> hits(List<SearchHit> results) throws IOException {
        return hits(results, Long.MAX_VALUE);
    }

    static List<Hit> hits(List<SearchHit> results, long budget) throws IOException {
        for (var hit : results) {
            budget -= (long) hit.content().length() + hit.provenanceJson().length() + hit.sourceKey().length();
            if (budget < 0) return null;
        }
        var hits = new ArrayList<Hit>();
        for (var hit : results) {
            hits.add(new Hit(hit.chunkId(), hit.sourceKey(), hit.generation(), hit.ordinal(), hit.content(),
                    JSON.readTree(hit.provenanceJson()), hit.cosineDistance()));
        }
        return List.copyOf(hits);
    }

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private final JDocIndex.DocumentIndexer index;
    private final HttpServer server;
    private final byte[] credential;
    private final HttpTelemetry telemetry;
    private static int setting(String name, int fallback, int min, int max) {
        int value = Integer.parseInt(System.getenv().getOrDefault(name, Integer.toString(fallback)));
        if (value < min || value > max) throw new IllegalArgumentException("invalid " + name);
        return value;
    }

    private final int jsonBytes = setting("DOCINDEX_HTTP_JSON_BYTES", 65536, 256, 16 << 20);
    private final int responseBytes = setting("DOCINDEX_HTTP_RESPONSE_BYTES", 16 << 20, 256, 256 << 20);
    private final int seconds = setting("DOCINDEX_HTTP_TIMEOUT_SECONDS", 60, 1, 3600);
    private final Semaphore permits = new Semaphore(setting("DOCINDEX_HTTP_CONCURRENCY", 8, 1, 1024));
    private final java.util.concurrent.ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
    private final java.util.concurrent.ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();
    private final CandidateTickets tickets;
    private boolean closed;

    public static String bindAddress(String configured) {
        if (configured == null || configured.equals("127.0.0.1")) return "127.0.0.1";
        if (configured.equals("0.0.0.0")) return configured;
        throw new IllegalArgumentException("DOCINDEX_HTTP_BIND must be 127.0.0.1 or 0.0.0.0");
    }

    public IndexHttpServer(JDocIndex.DocumentIndexer index, int port, String token, String bind) throws IOException {
        this(index, port, token, bind, false);
    }

    public IndexHttpServer(JDocIndex.DocumentIndexer index, int port, String token, String bind, boolean shared) throws IOException {
        this(index, port, token, bind, shared,
                CandidateTickets.configured(System.getenv().getOrDefault("DOCINDEX_RERANK_MODE", "off")));
    }

    IndexHttpServer(JDocIndex.DocumentIndexer index, int port, String token, String bind, boolean shared,
                    CandidateTickets tickets) throws IOException {
        this.tickets = tickets;
        if (!shared && (token == null || token.isBlank() || token.length() < 16)) {
            throw new IllegalArgumentException("DOCINDEX_HTTP_TOKEN must contain at least 16 characters");
        }
        this.index = index;
        credential = shared ? null : ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        String metricsToken = System.getenv("DOCINDEX_METRICS_TOKEN");
        if (metricsToken != null && metricsToken.equals(token)) {
            throw new IllegalArgumentException("Use distinct API and metrics credentials");
        }
        telemetry = new HttpTelemetry(metricsToken, System.getenv("DOCINDEX_OTLP_TRACES_URL"));
        server = HttpServer.create(new InetSocketAddress(bindAddress(bind), port), 32);
        server.setExecutor(requests);
        server.createContext("/", this::handle);
        deadlines.scheduleAtFixedRate(tickets::expire, 1, 1, TimeUnit.SECONDS);
    }

    public int port() { return server.getAddress().getPort(); }
    public String host() { return server.getAddress().getHostString(); }
    public void start() { server.start(); }

    static Runnable expiry(Thread handler, Runnable disconnect) {
        return () -> {
            handler.interrupt();
            disconnect.run();
        };
    }

    private void handle(HttpExchange x) throws IOException {
        var observation = telemetry.begin(x);
        try (x) {
            if (!permits.tryAcquire()) {
                reply(x, 429, Map.of("errorCode","BUSY"));
                return;
            }
            var timeout = deadlines.schedule(expiry(Thread.currentThread(), x::close), seconds, TimeUnit.SECONDS);
            try {
                if (telemetry.scrape(x)) return;
                String route = x.getRequestMethod() + " " + x.getRequestURI().getRawPath();
                if (route.equals("GET /health")) {
                    reply(x, 200, Map.of("status","UP"));
                    return;
                }
                if (HttpDocumentation.serve(x, route)) return;
                String auth = x.getRequestHeaders().getFirst("Authorization");
                if (credential == null) {
                    if (auth == null || !auth.startsWith("Bearer ") || auth.length() != 87) {
                        reply(x, 401, Map.of("errorCode","UNAUTHORIZED"));
                        return;
                    }
                    JDocIndex.DocumentIndexer client;
                    try {
                        client = index.authorized(header(x, "X-Collection"), auth.substring(7));
                    } catch (SecurityException | IllegalArgumentException invalid) {
                        reply(x, 401, Map.of("errorCode","UNAUTHORIZED"));
                        return;
                    }
                    try (client) { route(x, route, client); }
                    return;
                }
                if (auth == null || !MessageDigest.isEqual(credential, auth.getBytes(StandardCharsets.UTF_8))) {
                    reply(x, 401, Map.of("errorCode","UNAUTHORIZED"));
                    return;
                }
                route(x, route, index);
            } catch (JDocIndex.CollectionLimit denied) {
                reply(x, 429, Map.of("errorCode", "COLLECTION_LIMIT"));
            } catch (SecurityException denied) {
                reply(x, 403, Map.of("errorCode","FORBIDDEN"));
            } catch (InputTooLargeException large) {
                reply(x, 413, Map.of("errorCode","BODY_TOO_LARGE"));
            } catch (IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException invalid) {
                reply(x, 400, Map.of("errorCode","INVALID_REQUEST"));
            } catch (CandidateTickets.Unavailable failed) {
                reply(x, 503, Map.of("errorCode", failed.getMessage()));
            } catch (dev.docindex.app.jdbc.TaskSearch.SnapshotMismatch changed) {
                reply(x, 409, Map.of("errorCode", "SNAPSHOT_MISMATCH"));
            } catch (dev.docindex.app.jdbc.JobEmbeddings.VectorUnavailable failure) {
                boolean query = "POST".equals(x.getRequestMethod()) && switch (x.getRequestURI().getRawPath()) {
                    case "/v1/search", "/v1/search/advanced" -> true;
                    default -> false;
                };
                reply(x, 503, Map.of("errorCode", query ? "VECTOR_UNAVAILABLE" : "SERVICE_UNAVAILABLE"));
            } catch (SQLException | IOException failure) {
                reply(x, 503, Map.of("errorCode","SERVICE_UNAVAILABLE"));
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            } finally {
                timeout.cancel(false);
                permits.release();
            }
        } finally {
            telemetry.end(observation, x.getResponseCode());
        }
    }

    private void route(HttpExchange x, String route, JDocIndex.DocumentIndexer index) throws IOException, SQLException, InterruptedException {
        if (index.binding().readOnly() && !"POST /v1/search/advanced".equals(route)
                && !"POST /v1/search/rerank".equals(route) && !route.startsWith("GET /v1/jobs/")) throw new SecurityException("read-only index");
        switch (route) {
            case "POST /v1/collections" -> reply(x, 201, index.createCollection(field(json(x), "name")));
            case "POST /v1/index-jobs" -> {
                String name = header(x,"X-Filename");
                if (!name.matches("[^/\\\\:\\p{Cntrl}]{1,240}[.][A-Za-z0-9]{1,16}")) {
                    throw new IllegalArgumentException("Invalid filename");
                }
                String length = x.getRequestHeaders().getFirst("Content-Length");
                long maxBytes = dev.docindex.app.jdbc.JobArtifacts.maxInputBytes();
                if (length != null && Long.parseLong(length) > maxBytes) {
                    throw new InputTooLargeException(maxBytes);
                }
                var result = index.submit(header(x,"X-Collection"), header(x,"X-Source-Key"),
                        header(x,"Idempotency-Key"), name, x::getRequestBody);
                reply(x, result.jobId() == null ? 200 : 202, result);
            }
            case "POST /v1/search/advanced" -> {
                var body = json(x);
                reply(x, 200, body != null && body.has("mode")
                        ? tickets.search(index, x.getRequestHeaders().getFirst("Authorization"), body)
                        : advanced(index, body));
            }
            case "POST /v1/search/rerank" -> reply(x, 200,
                    tickets.score(index, x.getRequestHeaders().getFirst("Authorization"), json(x)));
            case "POST /v1/search" -> {
                var body = json(x);
                var result = hits(index.search(field(body,"collection"), field(body,"query"),
                        searchLimit(body)), responseBytes);
                if (result == null) reply(x, 500, Map.of("errorCode", "RESPONSE_TOO_LARGE"));
                else reply(x, 200, result);
            }
            default -> {
                var path = x.getRequestURI().getRawPath().split("/", -1);
                if (route.startsWith("DELETE /v1/sources/") && path.length == 4) {
                    String key = URLDecoder.decode(path[3].replace("+","%2B"), StandardCharsets.UTF_8);
                    reply(x, 200, index.delete(header(x,"X-Collection"), key, header(x,"Idempotency-Key")));
                } else if (route.startsWith("GET /v1/jobs/") && path.length == 4) {
                    var job = index.getJob(UUID.fromString(path[3]));
                    com.fasterxml.jackson.databind.node.ObjectNode body = JSON.valueToTree(job);
                    body.put("businessStatus", job.status());
                    reply(x, 200, body);
                } else if (route.startsWith("POST /v1/jobs/") && path.length == 5) {
                    UUID id = UUID.fromString(path[3]);
                    switch (path[4]) {
                        case "cancel" -> reply(x, 200, Map.of("id",id,"status",index.cancel(id)));
                        case "retry" -> reply(x, 202, index.retry(id, header(x,"Idempotency-Key"), "http"));
                        case "review" -> {
                            var body = json(x);
                            String decision = field(body,"decision");
                            if (!List.of("APPROVE","REJECT").contains(decision)) throw new IllegalArgumentException();
                            if (body.hasNonNull("reason") && !body.path("reason").isTextual())
                                throw new IllegalArgumentException("invalid review reason");
                            reply(x, 200, index.review(id, field(body,"reportHash"), field(body,"actor"),
                                    header(x,"Idempotency-Key"), decision.equals("APPROVE"), body.path("reason").asText(null)));
                        }
                        default -> missing(x);
                    }
                } else missing(x);
            }
        }
    }

    private static String header(HttpExchange x, String name) {
        String value = x.getRequestHeaders().getFirst(name);
        if (value == null || value.isBlank() || value.length() > 256) throw new IllegalArgumentException();
        return value;
    }

    private record Advanced(String collection, String query, Integer limit, Integer window, Double relevance,
                            Boolean distinctSources, Double duplicateThreshold, Integer neighbors,
                            Double lexical, Double vector, List<String> expansions, List<String> sources,
                            Long minimumGeneration, Long maximumGeneration, Double phraseBoost) {}

    private static <T> T value(T input, T fallback) { return input == null ? fallback : input; }

    public static List<dev.docindex.app.jdbc.TaskSearch.Result> advanced(JDocIndex.DocumentIndexer index, JsonNode body)
            throws IOException, SQLException, InterruptedException {
        if (body == null || !body.isObject()) throw new IllegalArgumentException();
        int limit = searchLimit(body);
        for (String name : List.of("window", "neighbors", "minimumGeneration", "maximumGeneration"))
            if (body.has(name) && !body.get(name).isIntegralNumber()) throw new IllegalArgumentException(name);
        for (String name : List.of("sources", "expansions")) if (body.has(name)) {
            if (!body.get(name).isArray()) throw new IllegalArgumentException(name);
            for (var item : body.get(name)) if (!item.isTextual()) throw new IllegalArgumentException(name);
        }
        var request = JSON.treeToValue(body, Advanced.class);
        var plan = new dev.docindex.rag.SearchPlan(limit, value(request.window, Math.max(50, limit)),
                value(request.relevance, 1d), value(request.distinctSources, false),
                value(request.duplicateThreshold, 1d), value(request.neighbors, 0));
        var filter = new dev.docindex.app.jdbc.TaskSearch.Filter(value(request.sources, List.of()),
                value(request.minimumGeneration, 0L), value(request.maximumGeneration, Long.MAX_VALUE));
        var options = new dev.docindex.app.jdbc.TaskSearch.Options(plan, value(request.lexical, 1d),
                value(request.vector, 1d), value(request.expansions, List.of()), filter);
        return index.advanced(field(body, "collection"), field(body, "query"), options,
                request.phraseBoost == null ? null : dev.docindex.rag.Retrieval.phraseBoost(request.phraseBoost));
    }

    public static int searchLimit(JsonNode body) {
        var value = body.get("limit");
        if (value == null) return 5;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1 || value.intValue() > 100)
            throw new IllegalArgumentException("limit must be an integer between 1 and 100");
        return value.intValue();
    }

    private static String field(JsonNode body, String name) {
        if (body == null || !body.path(name).isTextual() || body.path(name).asText().isBlank()) {
            throw new IllegalArgumentException();
        }
        return body.path(name).asText();
    }

    private JsonNode json(HttpExchange x) throws IOException {
        byte[] bytes = x.getRequestBody().readNBytes(jsonBytes + 1);
        if (bytes.length > jsonBytes) throw new InputTooLargeException(jsonBytes);
        return JSON.readTree(bytes);
    }

    private void missing(HttpExchange x) throws IOException {
        reply(x, 404, Map.of("errorCode","NOT_FOUND"));
    }

    static byte[] serialize(Object body, int max) throws IOException {
        var bytes = new java.io.ByteArrayOutputStream(Math.min(max, 8192));
        var output = new java.io.OutputStream() {
            boolean tooLarge;
            @Override public void write(int b) throws IOException {
                if (bytes.size() >= max) reject();
                bytes.write(b);
            }
            @Override public void write(byte[] data, int off, int len) throws IOException {
                if (len > max - bytes.size()) reject();
                bytes.write(data, off, len);
            }
            void reject() throws IOException {
                tooLarge = true;
                throw new IOException("HTTP response limit");
            }
        };
        try { JSON.writeValue(output, body); }
        catch (IOException failure) {
            if (output.tooLarge) return null;
            throw failure;
        }
        return bytes.toByteArray();
    }

    private void reply(HttpExchange x, int status, Object body) throws IOException {
        byte[] data = serialize(body, responseBytes);
        if (data == null) {
            status = 500;
            data = JSON.writeValueAsBytes(Map.of("errorCode", "RESPONSE_TOO_LARGE"));
        }
        x.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        x.sendResponseHeaders(status, data.length);
        x.getResponseBody().write(data);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        server.stop(1);
        deadlines.shutdownNow();
        requests.shutdownNow();
        tickets.close();
        telemetry.close();
    }
}
