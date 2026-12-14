package dev.docindex.embedding.ollama;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Bounded client for a configured Ollama endpoint and frozen model identity. */
public final class OllamaEmbeddingClient {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final URI base;
    private final HttpClient http;
    private final Duration timeout;
    private final long timeoutNanos;
    private final int maxBodyBytes;
    private final int maxBatchSize;
    private final Semaphore slots;

    public OllamaEmbeddingClient(URI base, HttpClient http, Duration timeout,
                                 int maxBodyBytes, int maxBatchSize, int maxConcurrent) {
        if (base.getHost() == null || !("http".equalsIgnoreCase(base.getScheme())
                || "https".equalsIgnoreCase(base.getScheme())) || base.getUserInfo() != null
                || base.getQuery() != null || base.getFragment() != null) {
            throw new IllegalArgumentException("Ollama endpoint must be an HTTP(S) base URL");
        }
        if (http.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("Ollama transport must disable redirects");
        }
        this.timeoutNanos = Objects.requireNonNull(timeout, "timeout").toNanos();
        if (timeoutNanos <= 0 || maxBodyBytes <= 0 || maxBatchSize <= 0 || maxConcurrent <= 0) {
            throw new IllegalArgumentException("Ollama time, size and concurrency limits must be positive");
        }
        this.base = base.toString().endsWith("/") ? base : URI.create(base + "/");
        this.http = http;
        this.timeout = timeout;
        this.maxBodyBytes = maxBodyBytes;
        this.maxBatchSize = maxBatchSize;
        this.slots = new Semaphore(maxConcurrent);
    }

    public Profile probe(String modelId) throws IOException, InterruptedException {
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("Ollama model ID is required");
        }
        acquireSlot();
        try {
            String digest = modelDigest(modelId);
            var vectors = requestEmbeddings(modelId, List.of("JDocIndex embedding probe"), 0);
            checkDigest(modelId, digest);
            return new Profile(modelId, digest, vectors.vectors().getFirst().size());
        } finally {
            slots.release();
        }
    }

    public List<List<Float>> embed(Profile profile, List<String> input) throws IOException, InterruptedException {
        return embedMeasured(profile, input).vectors();
    }

    /** Only a single-input response can attribute a provider count to a particular chunk. */
    public record Measured(List<List<Float>> vectors, Integer actualTokens) {}

    public Measured embedMeasured(Profile profile, List<String> input) throws IOException, InterruptedException {
        Objects.requireNonNull(profile, "profile");
        List<String> texts = List.copyOf(input);
        if (texts.isEmpty() || texts.size() > maxBatchSize || texts.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Invalid Ollama embedding batch");
        }
        acquireSlot();
        try {
            checkDigest(profile.modelId(), profile.digest());
            var vectors = requestEmbeddings(profile.modelId(), texts, profile.dimensions());
            checkDigest(profile.modelId(), profile.digest());
            return vectors;
        } finally {
            slots.release();
        }
    }

    private void acquireSlot() throws IOException, InterruptedException {
        if (!slots.tryAcquire(timeoutNanos, TimeUnit.NANOSECONDS)) {
            throw new HttpTimeoutException("Ollama concurrency wait exceeded the timeout");
        }
    }

    public void verifyProfile(Profile profile) throws IOException, InterruptedException {
        acquireSlot();
        try {
            checkDigest(profile.modelId(), profile.digest());
        } finally {
            slots.release();
        }
    }

    private void checkDigest(String model, String expected) throws IOException, InterruptedException {
        if (!expected.equals(modelDigest(model))) {
            throw new IOException("Ollama model digest changed");
        }
    }

    private String modelDigest(String modelId) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(base.resolve("api/tags")).timeout(timeout).GET().build();
        JsonNode document = send(request);
        for (JsonNode model : document.path("models")) {
            if (modelId.equals(model.path("name").asText()) || modelId.equals(model.path("model").asText())) {
                String digest = model.path("digest").asText();
                if (!validDigest(digest)) {
                    throw new IOException("Ollama returned an invalid model digest");
                }
                return digest;
            }
        }
        throw new IOException("Configured Ollama model is missing from the local catalog");
    }

    public Integer contextLength(Profile profile) throws IOException, InterruptedException {
        acquireSlot();
        try {
            checkDigest(profile.modelId(), profile.digest());
            var request = HttpRequest.newBuilder(base.resolve("api/show")).timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(Map.of("model", profile.modelId()))))
                    .build();
            var info = send(request).path("model_info");
            var length = info.path(info.path("general.architecture").asText() + ".context_length");
            checkDigest(profile.modelId(), profile.digest());
            return length.isIntegralNumber() && length.canConvertToInt() && length.intValue() > 0
                    ? length.intValue() : null;
        } finally {
            slots.release();
        }
    }

    private Measured requestEmbeddings(String model, List<String> texts, int dimensions)
            throws IOException, InterruptedException {
        if (texts.stream().mapToLong(String::length).sum() > maxBodyBytes) {
            throw new IOException("Ollama request exceeds its byte limit");
        }
        byte[] payload = JSON.writeValueAsBytes(Map.of("model", model, "input", texts, "truncate", false));
        if (payload.length > maxBodyBytes) {
            throw new IOException("Ollama request exceeds its byte limit");
        }
        var request = HttpRequest.newBuilder(base.resolve("api/embed")).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build();
        var response = send(request);
        var encoded = response.path("embeddings");
        if (!model.equals(response.path("model").asText()) || !encoded.isArray() || encoded.size() != texts.size()) {
            throw new IOException("Ollama response model or vector count does not match the request");
        }
        int expectedDimensions = dimensions == 0 ? encoded.get(0).size() : dimensions;
        var vectors = new ArrayList<List<Float>>(texts.size());
        for (JsonNode vector : encoded) {
            vectors.add(readVector(vector, expectedDimensions));
        }
        var usage = response.path("prompt_eval_count");
        Integer tokens = texts.size() == 1 && usage.isIntegralNumber() && usage.canConvertToInt()
                && usage.intValue() > 0 ? usage.intValue() : null;
        return new Measured(List.copyOf(vectors), tokens);
    }

    private static List<Float> readVector(JsonNode vector, int dimensions) throws IOException {
        if (dimensions == 0 || !vector.isArray() || vector.size() != dimensions) {
            throw new IOException("Ollama returned an unexpected vector dimension");
        }
        var values = new ArrayList<Float>(dimensions);
        boolean nonzero = false;
        for (JsonNode coordinate : vector) {
            float value = coordinate.floatValue();
            if (!coordinate.isNumber() || !Float.isFinite(value)) {
                throw new IOException("Ollama returned a non-finite or non-numeric coordinate");
            }
            values.add(value);
            nonzero |= value != 0.0f;
        }
        if (!nonzero) {
            throw new IOException("Ollama returned a zero vector");
        }
        return List.copyOf(values);
    }

    private JsonNode send(HttpRequest request) throws IOException, InterruptedException {
        var task = http.sendAsync(request, response -> new LimitedBody(maxBodyBytes));
        HttpResponse<byte[]> response;
        try {
            response = task.get(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException failure) {
            task.cancel(true);
            throw new HttpTimeoutException("Ollama response exceeded the timeout");
        } catch (InterruptedException failure) {
            task.cancel(true);
            throw failure;
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IOException("Ollama request failed", failure.getCause());
        }
        if (response.statusCode() != 200) {
            boolean tooLong = response.statusCode() == 400 && request.uri().equals(base.resolve("api/embed"))
                    && reportsInputTooLong(response.body());
            throw new OllamaHttpException(response.statusCode(), tooLong);
        }
        JsonNode body = JSON.readTree(response.body());
        if (body == null || !body.isObject()) {
            throw new IOException("Ollama returned an invalid JSON response");
        }
        return body;
    }

    private static boolean reportsInputTooLong(byte[] body) {
        try {
            var json = JSON.readTree(body);
            return json != null && "input length exceeds maximum context length".equals(json.path("error").textValue());
        } catch (IOException malformed) {
            return false;
        }
    }

    private static boolean validDigest(String digest) {
        return digest != null && digest.matches("(?:sha256:)?[0-9a-f]{64}");
    }

    public record Profile(String modelId, String digest, int dimensions) {
        public Profile {
            if (modelId == null || modelId.isBlank() || !validDigest(digest) || dimensions < 1) {
                throw new IllegalArgumentException("Invalid Ollama embedding profile");
            }
        }
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> completion = new CompletableFuture<>();
        private Flow.Subscription upstream;

        private LimitedBody(int limit) {
            this.limit = limit;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return completion;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            upstream = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > limit - bytes.size()) {
                    completion.completeExceptionally(new IOException("Ollama response exceeds its byte limit"));
                    upstream.cancel();
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
        }

        @Override
        public void onError(Throwable failure) {
            completion.completeExceptionally(failure);
        }

        @Override
        public void onComplete() {
            completion.complete(bytes.toByteArray());
        }
    }
}
