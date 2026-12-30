package dev.docindex.http.json;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.http.json.SiliconFlow.*;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.Flow;
import java.nio.ByteBuffer;

/** The reverse service has a separate identity. Neither endpoint accepts a request-supplied URI. */
final class ProviderHttp implements Permits {
    private static final URI INTERNAL = URI.create("https://backend:8443/api/v1/internal/rag/");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final HttpClient client;
    private final String service;

    ProviderHttp(HttpClient client, Map<String, String> env) {
        this.client = client;
        service = credential(env, "RAG_SERVICE_TOKEN");
        if (service.equals(env.get("DOCINDEX_EMBEDDING_KEY")) || service.equals(env.get("DOCINDEX_RERANK_KEY"))) {
            throw new IllegalArgumentException("separate service identity required");
        }
    }

    static String credential(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || !value.matches("[!-~]{1,4096}") || value.equals(env.get("INDEX_TOKEN"))
                || value.equals(env.get("DOCINDEX_HTTP_TOKEN"))) throw new IllegalArgumentException("invalid credential");
        return value;
    }

    @Override public long reserve(Attempt attempt) throws IOException, InterruptedException {
        var data = post("reservations", attempt, attempt.attemptId(), attempt.deadlineEpochMs());
        var expiry = data.path("expiresAtEpochMs");
        if (!expiry.isIntegralNumber() || !expiry.canConvertToLong()) throw new Failure(Reason.DENIED);
        return expiry.longValue();
    }

    @Override public boolean settle(Receipt receipt, long deadlineEpochMs) throws IOException, InterruptedException {
        var result = post("settlements", receipt, receipt.attemptId(), deadlineEpochMs);
        if (!result.path("usable").isBoolean()) throw new Failure(Reason.DENIED);
        return result.path("usable").booleanValue();
    }

    private JsonNode post(String path, Object payload, UUID attempt, long deadline)
            throws IOException, InterruptedException {
        var reply = send(client, INTERNAL.resolve(path), service, encode(payload), deadline, 8192);
        if (reply.statusCode() != 200) throw new Failure(Reason.DENIED);
        var result = parse(reply);
        if (!attempt.toString().equals(result.path("attemptId").textValue())) throw new Failure(Reason.DENIED);
        return result;
    }

    static byte[] encode(Object value) throws Failure {
        try {
            return JSON.writeValueAsBytes(value);
        } catch (IOException e) {
            throw new Failure(Reason.BAD_REQUEST);
        }
    }

    static JsonNode parse(HttpResponse<byte[]> response) throws Failure {
        String type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
        if (!"application/json".equalsIgnoreCase(type)) throw new Failure(Reason.FORMAT);
        try {
            var result = JSON.readTree(response.body());
            if (result != null && result.isObject() && !result.has("error")) return result;
        } catch (IOException e) {
            // The parser exception may contain a private excerpt.
            throw new Failure(Reason.FORMAT);
        }
        throw new Failure(Reason.FORMAT);
    }

    static HttpResponse<byte[]> send(HttpClient http, URI uri, String key, byte[] body, long end, int limit)
            throws InterruptedException, Failure {
        long remaining = end - System.currentTimeMillis();
        if (remaining <= 0) throw new Failure(Reason.TIMEOUT);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(remaining);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(remaining))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .POST(once(body)).build();
        try {
            return JsonEndpoint.sendBounded(http, request, deadline, limit);
        } catch (HttpTimeoutException e) {
            throw new Failure(Reason.TIMEOUT);
        } catch (IOException | RuntimeException e) {
            throw new Failure(Reason.TRANSPORT);
        }
    }

    // A stale connection must never cause a second body transmission under one reservation.
    private static HttpRequest.BodyPublisher once(byte[] bytes) {
        return new HttpRequest.BodyPublisher() {
            private final AtomicBoolean used = new AtomicBoolean();
            public long contentLength() { return bytes.length; }
            public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
                if (!used.compareAndSet(false, true)) {
                    subscriber.onSubscribe(new Flow.Subscription() {
                        public void request(long n) {}
                        public void cancel() {}
                    });
                    subscriber.onError(new IOException("attempt already sent"));
                    return;
                }
                HttpRequest.BodyPublishers.ofByteArray(bytes).subscribe(subscriber);
            }
        };
    }
}
