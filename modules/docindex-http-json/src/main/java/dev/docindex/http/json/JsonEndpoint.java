package dev.docindex.http.json;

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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Fixed origin with bounded admission, request size, body and retries. Never include wire data in errors. */
public final class JsonEndpoint {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int LIMIT = 16 * 1024 * 1024;
    private final URI base;
    private final HttpClient client;
    private final Duration timeout;
    private final Semaphore slots;
    private final String key;
    private final long spacingNanos;
    private long nextStart;
    private final LongAdder attempts = new LongAdder();
    private final LongAdder retries = new LongAdder();
    private final LongAdder rejected = new LongAdder();

    public record Stats(long attempts, long retries, long rejected) {}
    public Stats stats() { return new Stats(attempts.sum(), retries.sum(), rejected.sum()); }

    public JsonEndpoint(URI base, HttpClient client, String apiKey, Duration timeout, int concurrency) {
        this(base, client, apiKey, timeout, concurrency, 0);
    }

    /** Zero disables pacing. The total deadline includes queueing, pacing, retries and body transfer. */
    public JsonEndpoint(URI base, HttpClient client, String apiKey, Duration timeout, int concurrency, int requestsPerSecond) {
        if (requestsPerSecond < 0 || requestsPerSecond > 1_000_000) throw new IllegalArgumentException("invalid rate");
        if (apiKey != null && !apiKey.isEmpty() && !apiKey.matches("[!-~]+")) {
            throw new IllegalArgumentException("invalid API credential");
        }
        spacingNanos = requestsPerSecond == 0 ? 0 : (999_999_999L + requestsPerSecond) / requestsPerSecond;
        nextStart = System.nanoTime();
        if ("api.siliconflow.cn".equalsIgnoreCase(base.getHost())
                || "api.siliconflow.cn.".equalsIgnoreCase(base.getHost())) {
            throw new IllegalArgumentException("SiliconFlow requires per-attempt authorization");
        }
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

    public String origin() { return base.toString(); }

    public JsonNode call(String method, String path, Object payload, String auth) throws IOException, InterruptedException {
        URI target = base.resolve(path);
        if (!target.toString().startsWith(base.toString())) throw new IllegalArgumentException("invalid endpoint path");
        long deadline = System.nanoTime() + timeout.toNanos();
        if (!slots.tryAcquire(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
            rejected.increment();
            throw new IOException("endpoint busy");
        }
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
                pace(deadline);
                var response = send(request, deadline, attempt);
                int status = response.statusCode();
                if (attempt < 2 && (status == 429 || status == 502 || status == 503 || status == 504)) {
                    long delay = 100L << attempt;
                    var retry = response.headers().firstValue("Retry-After");
                    if (retry.isPresent()) {
                        if (!retry.get().matches("[0-5]")) throw new IOException("endpoint deferred retry");
                        delay = Math.max(delay, Long.parseLong(retry.get()) * 1000);
                    }
                    if (TimeUnit.MILLISECONDS.toNanos(delay) >= deadline - System.nanoTime()) {
                        throw new java.net.http.HttpTimeoutException("retry exceeds deadline");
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

    private void pace(long deadline) throws InterruptedException, IOException {
        if (spacingNanos == 0) return;
        long delay;
        synchronized (this) {
            long now = System.nanoTime();
            delay = Math.max(0, nextStart - now);
            if (delay >= deadline - now) {
                rejected.increment();
                throw new java.net.http.HttpTimeoutException("rate limit exceeds deadline");
            }
            nextStart = now + delay + spacingNanos;
        }
        TimeUnit.NANOSECONDS.sleep(delay);
    }

    private HttpResponse<byte[]> send(HttpRequest request, long deadline, int attempt)
            throws IOException, InterruptedException {
        if (deadline - System.nanoTime() <= 0) throw new java.net.http.HttpTimeoutException("deadline exceeded");
        attempts.increment();
        if (attempt > 0) retries.increment();
        return sendBounded(client, request, deadline, LIMIT);
    }

    static HttpResponse<byte[]> sendBounded(HttpClient client, HttpRequest request, long deadline, int limit)
            throws IOException, InterruptedException {
        if (deadline - System.nanoTime() <= 0) throw new java.net.http.HttpTimeoutException("deadline exceeded");
        var future = client.sendAsync(request, _ -> bounded(limit));
        try {
            return future.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new java.net.http.HttpTimeoutException("endpoint deadline exceeded");
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException failure) throw failure;
            throw new IOException("HTTP transport failed");
        }
    }

    public static final class Status extends IOException {
        public final int code;
        Status(int code) {
            super("endpoint HTTP " + code);
            this.code = code;
        }
    }

    private static HttpResponse.BodySubscriber<byte[]> bounded(int limit) {
        var delegate = HttpResponse.BodySubscribers.ofByteArray();
        return new HttpResponse.BodySubscriber<>() {
            private Flow.Subscription subscription;
            private int remaining = limit;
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
