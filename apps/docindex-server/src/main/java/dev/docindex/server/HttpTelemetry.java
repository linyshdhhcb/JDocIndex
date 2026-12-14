package dev.docindex.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

/** Per-server, bounded observation. Never use raw paths, tenants, bodies or job identifiers as labels. */
final class HttpTelemetry implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern PARENT = Pattern.compile("00-([0-9a-f]{32})-([0-9a-f]{16})-(0[01])");
    private final byte[] credential;
    private final URI collector;
    private final HttpClient client;
    private final Semaphore exports = new Semaphore(8);
    private final LongAdder dropped = new LongAdder();
    private final Map<String, Stats> counters = new ConcurrentHashMap<>();

    private static final class Stats {
        final LongAdder requests = new LongAdder();
        final LongAdder nanos = new LongAdder();
    }

    HttpTelemetry(String token, String endpoint) {
        if (token != null && !token.matches("[!-~]{16,256}")) {
            throw new IllegalArgumentException("Invalid DOCINDEX_METRICS_TOKEN");
        }
        credential = token == null ? null : ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        collector = endpoint == null ? null : URI.create(endpoint);
        if (collector != null && (collector.getHost() == null || collector.getUserInfo() != null
                || collector.getFragment() != null || collector.getQuery() != null
                || !List.of("http", "https").contains(collector.getScheme()))) {
            throw new IllegalArgumentException("Invalid DOCINDEX_OTLP_TRACES_URL");
        }
        client = collector == null ? null : HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    boolean scrape(HttpExchange x) throws IOException {
        if (!"GET".equals(x.getRequestMethod()) || !"/metrics".equals(x.getRequestURI().getRawPath())) return false;
        String header = x.getRequestHeaders().getFirst("Authorization");
        if (credential == null || header == null || !MessageDigest.isEqual(credential, header.getBytes(StandardCharsets.UTF_8))) {
            x.sendResponseHeaders(credential == null ? 404 : 401, -1);
            return true;
        }
        byte[] bytes = render().getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        x.sendResponseHeaders(200, bytes.length);
        x.getResponseBody().write(bytes);
        return true;
    }

    String render() {
        var text = new StringBuilder("# TYPE jdocindex_http_requests_total counter\n");
        counters.forEach((key, stats) -> text.append("jdocindex_http_requests_total").append(key)
                .append(' ').append(stats.requests.sum()).append('\n'));
        text.append("# TYPE jdocindex_http_duration_seconds_total counter\n");
        counters.forEach((key, stats) -> text.append("jdocindex_http_duration_seconds_total").append(key)
                .append(' ').append(stats.nanos.sum() / 1e9).append('\n'));
        text.append(dev.docindex.core.parser.StageTimer.prometheus());
        return text.append("# TYPE jdocindex_spans_dropped_total counter\njdocindex_spans_dropped_total ")
                .append(dropped.sum()).append('\n').toString();
    }

    static String operation(String path) {
        return switch (path) {
            case "/health" -> "health";
            case "/v1/index-jobs" -> "submit";
            case "/v1/search", "/v1/search/advanced" -> "search";
            case "/v1/collections" -> "collections";
            default -> path.startsWith("/v1/sources/") ? "sources" : path.startsWith("/v1/jobs/") ? "jobs" : "other";
        };
    }

    record Span(String name, long start, String trace, String parent, String span, long epoch) {}

    Span begin(HttpExchange x) {
        String name = operation(x.getRequestURI().getRawPath());
        if (collector == null) return new Span(name, System.nanoTime(), null, null, null, 0);
        var m = PARENT.matcher(String.valueOf(x.getRequestHeaders().getFirst("traceparent")));
        boolean valid = m.matches() && !m.group(1).equals("0".repeat(32)) && !m.group(2).equals("0".repeat(16));
        if (valid && m.group(3).equals("00")) return new Span(name, System.nanoTime(), null, null, null, 0);
        var now = Instant.now();
        String trace = valid ? m.group(1) : UUID.randomUUID().toString().replace("-", "");
        String span = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        x.getResponseHeaders().set("X-Trace-Id", trace);
        return new Span(name, System.nanoTime(), trace, valid ? m.group(2) : "", span,
                now.getEpochSecond() * 1_000_000_000L + now.getNano());
    }

    void end(Span span, int code) {
        long duration = System.nanoTime() - span.start();
        String label = "{operation=\"" + span.name() + "\",status=\"" + (code < 100 ? 0 : code / 100) + "xx\"}";
        var stats = counters.computeIfAbsent(label, ignored -> new Stats());
        stats.requests.increment();
        stats.nanos.add(duration);
        if (span.trace() == null) return;
        if (!exports.tryAcquire()) {
            dropped.increment();
            return;
        }
        try {
            var data = Map.of("traceId", span.trace(), "spanId", span.span(), "parentSpanId", span.parent(),
                    "name", "jdocindex." + span.name(), "kind", 2,
                    "startTimeUnixNano", Long.toString(span.epoch()), "endTimeUnixNano", Long.toString(span.epoch() + duration),
                    "attributes", List.of(Map.of("key", "http.response.status_code", "value", Map.of("intValue", Integer.toString(code)))),
                    "status", Map.of("code", code >= 500 || code < 0 ? 2 : 0));
            var resource = Map.of("attributes", List.of(Map.of("key", "service.name", "value", Map.of("stringValue", "jdocindex"))));
            var envelope = Map.of("resourceSpans", List.of(Map.of("resource", resource,
                    "scopeSpans", List.of(Map.of("spans", List.of(data))))));
            var request = HttpRequest.newBuilder(collector).timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(envelope))).build();
            client.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((response, error) -> {
                if (error != null || response.statusCode() / 100 != 2) dropped.increment();
                exports.release();
            });
        } catch (IOException | RuntimeException failure) {
            dropped.increment();
            exports.release();
        }
    }

    @Override public void close() {
        if (client != null) client.close();
    }
}
