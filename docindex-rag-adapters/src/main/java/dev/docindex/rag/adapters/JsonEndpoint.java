package dev.docindex.rag.adapters;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Fixed origin with bounded admission, request size, body and retries. Never include wire data in errors. */
public final class JsonEndpoint {
    static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int LIMIT = 16 * 1024 * 1024;
    private final URI base;
    private final HttpClient client;
    private final Duration timeout;
    private final Semaphore slots;
    private final String key;

    public JsonEndpoint(URI base, HttpClient client, String apiKey, Duration timeout, int concurrency) {
        if (base.getHost() == null || base.getRawUserInfo() != null || base.getRawQuery() != null
                || base.getFragment() != null || client.followRedirects() != HttpClient.Redirect.NEVER
                || timeout.toMillis() < 1 || timeout.compareTo(Duration.ofMinutes(10)) > 0 || concurrency < 1
                || !("https".equals(base.getScheme()) || ("http".equals(base.getScheme())
                && Set.of("localhost", "127.0.0.1", "[::1]").contains(base.getHost())))) {
            throw new IllegalArgumentException("use fixed HTTPS or loopback HTTP, no redirects, positive limits");
        }
        this.base = base.toString().endsWith("/") ? base : URI.create(base + "/");
        this.client = client;
        this.key = apiKey;
        this.timeout = timeout;
        this.slots = new Semaphore(concurrency, true);
    }

    String origin() { return base.toString(); }

    JsonNode call(String method, String path, Object payload, String auth) throws IOException, InterruptedException {
        URI target = base.resolve(path);
        if (!target.toString().startsWith(base.toString())) throw new IllegalArgumentException("invalid endpoint path");
        if (!slots.tryAcquire(timeout.toMillis(), TimeUnit.MILLISECONDS)) throw new IOException("endpoint busy");
        try {
            byte[] bytes = payload instanceof byte[] raw ? raw : JSON.writeValueAsBytes(payload);
            if (bytes.length > LIMIT) throw new IOException("request too large");
            var builder = HttpRequest.newBuilder(target).timeout(timeout)
                    .header("Content-Type", payload instanceof byte[] ? "application/x-ndjson" : "application/json")
                    .method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofByteArray(bytes));
            if (key != null && !key.isBlank()) {
                if ("api-key".equals(auth)) builder.header("api-key", key);
                else builder.header("Authorization", auth + " " + key);
            }
            var request = builder.build();
            for (int attempt = 0; ; attempt++) {
                var response = client.send(request, _ -> bounded());
                int status = response.statusCode();
                if (attempt < 2 && (status == 429 || status == 502 || status == 503 || status == 504)) {
                    long delay = 100L << attempt;
                    var retry = response.headers().firstValue("Retry-After");
                    if (retry.isPresent()) {
                        if (!retry.get().matches("[0-5]")) throw new IOException("endpoint deferred retry");
                        delay = Math.max(delay, Long.parseLong(retry.get()) * 1000);
                    }
                    Thread.sleep(delay);
                    continue;
                }
                if (status < 200 || status >= 300) throw new Status(status);
                try {
                    var json = JSON.readTree(response.body());
                    if (json != null && json.isObject()) return json;
                } catch (IOException ignored) {
                    // Malformed response may include input texts or secrets.
                }
                throw new IOException("expected JSON object");
            }
        } finally {
            slots.release();
        }
    }

    static final class Status extends IOException {
        final int code;
        Status(int code) {
            super("endpoint HTTP " + code);
            this.code = code;
        }
    }

    private static HttpResponse.BodySubscriber<byte[]> bounded() {
        var delegate = HttpResponse.BodySubscribers.ofByteArray();
        return new HttpResponse.BodySubscriber<>() {
            private Flow.Subscription subscription;
            private int remaining = LIMIT;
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
}
