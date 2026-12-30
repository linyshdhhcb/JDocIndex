package dev.docindex.http.json;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Operation-scoped, exact destination and per-attempt authorization. The host owns the HTTP client. */
public final class SiliconFlow {
    public static final String BASE = "https://api.siliconflow.cn/v1/";
    public static final String EMBEDDING = "Qwen/Qwen3-VL-Embedding-8B";
    public static final String RERANK = "Qwen/Qwen3-VL-Reranker-8B";
    public static final String PROBE = "合成测试：核对育苗表。";

    public enum Role { EMBEDDING, RERANK }
    public enum Reason { BAD_REQUEST, CREDENTIAL, QUOTA, RATE_LIMIT, SERVICE, FORMAT, TIMEOUT, TRANSPORT, DENIED }
    public enum Outcome { SUCCESS, FAILURE }

    public record Attempt(UUID requestId, UUID attemptId, Role role, String model,
                          String bodySha256, long deadlineEpochMs, String credentialGroup, long credentialVersion) {}
    public record Receipt(UUID requestId, UUID attemptId, Outcome outcome, int httpStatus, Long totalTokens) {}

    public interface Permits {
        /** Atomically consume one manifest authorization and reserve cost. Returns the absolute expiry. */
        long reserve(Attempt attempt) throws IOException, InterruptedException;
        /** A failure is never usable. A success requires fresh authorization at settlement. */
        boolean settle(Receipt receipt, long deadlineEpochMs) throws IOException, InterruptedException;
    }

    public static final class Failure extends IOException {
        private final Reason reason;
        Failure(Reason reason) {
            super("provider " + reason);
            this.reason = reason;
        }
        public Reason reason() { return reason; }
    }

    private record Credential(String key, String group, long version) {
        @Override public String toString() { return "[redacted]"; }
    }

    private final HttpClient http;
    private final Permits permits;
    private final Supplier<UUID> requests;
    private final Credential embeddingKey;
    private final Credential rerankKey;
    private final long deadline;

    public SiliconFlow(HttpClient http, Map<String, String> env, Instant end, Supplier<UUID> requests) {
        this(http, env, end, requests, new ProviderHttp(http, env));
    }

    /** A trusted host may supply its own authorization client. There is no unguarded fallback. */
    public SiliconFlow(HttpClient http, Map<String, String> env, Instant end, Supplier<UUID> requests, Permits permits) {
        if (!"true".equals(env.get("DOCINDEX_SILICONFLOW_ENABLED"))
                || http.followRedirects() != HttpClient.Redirect.NEVER
                || http.connectTimeout().isEmpty() || http.connectTimeout().get().compareTo(Duration.ofSeconds(5)) > 0
                || http.authenticator().isPresent() || http.cookieHandler().isPresent()) {
            throw new IllegalArgumentException("explicit protected provider configuration required");
        }
        this.http = http;
        this.requests = Objects.requireNonNull(requests);
        this.permits = Objects.requireNonNull(permits);
        this.deadline = Math.min(end.toEpochMilli(), System.currentTimeMillis() + 20_000);
        embeddingKey = configured(env, Role.EMBEDDING, EMBEDDING);
        rerankKey = configured(env, Role.RERANK, RERANK);
        if (embeddingKey == null && rerankKey == null) throw new IllegalArgumentException("no model configured");
    }

    private static Credential configured(Map<String, String> env, Role role, String model) {
        String prefix = "DOCINDEX_" + role;
        if (!env.containsKey(prefix + "_KEY")) return null;
        String address = env.get(prefix + "_URL");
        if (!(BASE.equals(address) || BASE.equals(address + "/")) || !model.equals(env.get(prefix + "_MODEL"))) {
            throw new IllegalArgumentException("unexpected model or origin");
        }
        String group = env.getOrDefault(prefix + "_CREDENTIAL_GROUP", "");
        String version = env.getOrDefault(prefix + "_CREDENTIAL_VERSION", "");
        if (!group.matches("[A-Za-z0-9_-]{1,64}") || !version.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("credential group and version required");
        }
        try {
            return new Credential(ProviderHttp.credential(env, prefix + "_KEY"), group, Long.parseLong(version));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid credential version");
        }
    }

    /** Only this constant synthetic input may discover a dimension. */
    public int probeDimensions() throws IOException, InterruptedException {
        return vectors(List.of(PROBE), 0).getFirst().size();
    }

    public List<List<Float>> embed(List<String> input, int dimensions) throws IOException, InterruptedException {
        if (dimensions < 1 || dimensions > 65536) throw new Failure(Reason.BAD_REQUEST);
        return vectors(input, dimensions);
    }

    private List<List<Float>> vectors(List<String> input, int dimensions) throws IOException, InterruptedException {
        var texts = checked(input);
        var body = new LinkedHashMap<String, Object>();
        body.put("model", EMBEDDING);
        body.put("input", texts);
        body.put("encoding_format", "float");
        return execute(Role.EMBEDDING, ProviderHttp.encode(body), response -> {
            int size = dimensions == 0 ? response.path("data").path(0).path("embedding").size() : dimensions;
            return ModelOutput.vectors(response, texts.size(), size);
        });
    }

    public List<Double> rerank(String query, List<String> input) throws IOException, InterruptedException {
        if (query == null || query.isBlank() || query.length() > 8192) throw new Failure(Reason.BAD_REQUEST);
        var documents = checked(input);
        var body = new LinkedHashMap<String, Object>();
        body.put("model", RERANK);
        body.put("query", query);
        body.put("documents", documents);
        body.put("top_n", documents.size());
        body.put("return_documents", false);
        return execute(Role.RERANK, ProviderHttp.encode(body), response -> ModelOutput.scores(response, documents.size()));
    }

    private static List<String> checked(List<String> input) throws Failure {
        if (input == null || input.isEmpty() || input.size() > 100) throw new Failure(Reason.BAD_REQUEST);
        int remaining = 262144;
        try {
            var texts = List.copyOf(input);
            for (var text : texts) {
                remaining -= text.length();
                if (text.isBlank() || remaining < 0) throw new Failure(Reason.BAD_REQUEST);
            }
            return texts;
        } catch (NullPointerException e) {
            throw new Failure(Reason.BAD_REQUEST);
        }
    }

    @FunctionalInterface
    private interface Decode<T> {
        T checked(JsonNode response) throws IOException;
    }

    private <T> T execute(Role role, byte[] body, Decode<T> decode) throws IOException, InterruptedException {
        Credential key = role == Role.EMBEDDING ? embeddingKey : rerankKey;
        if (key == null || body.length > 1048576) throw new Failure(Reason.BAD_REQUEST);
        UUID previous = null;
        for (;;) {
            if (System.currentTimeMillis() >= deadline) throw new Failure(Reason.TIMEOUT);
            UUID request;
            try {
                request = requests.get();
            } catch (RuntimeException e) {
                throw new Failure(Reason.DENIED);
            }
            if (request == null && previous != null) throw new Failure(Reason.RATE_LIMIT);
            if (request == null || request.equals(previous)) throw new Failure(Reason.DENIED);
            var attempt = new Attempt(request, UUID.randomUUID(), role,
                    role == Role.EMBEDDING ? EMBEDDING : RERANK, digest(body), deadline, key.group(), key.version());
            long expiry = Math.min(deadline, reserve(attempt));
            var result = new Result<T>();
            try {
                if (expiry <= System.currentTimeMillis() + 200) throw new Failure(Reason.TIMEOUT);
                result.read(http, attempt, key.key(), body, expiry, decode);
            } finally {
                settle(result.receipt(attempt));
            }
            if (System.currentTimeMillis() >= expiry) throw new Failure(Reason.TIMEOUT);
            if (result.status == 200) return result.value;
            if (previous != null || result.delay < 0 || System.currentTimeMillis() + result.delay + 250 >= deadline) {
                throw new Failure(reason(result.status));
            }
            previous = request;
            Thread.sleep(result.delay);
        }
    }

    private long reserve(Attempt attempt) throws Failure, InterruptedException {
        try {
            return permits.reserve(attempt);
        } catch (IOException | RuntimeException e) {
            throw new Failure(Reason.DENIED);
        }
    }

    private void settle(Receipt receipt) throws Failure, InterruptedException {
        try {
            boolean usable = permits.settle(receipt, deadline);
            if (receipt.outcome() == Outcome.FAILURE || usable) return;
        } catch (IOException | RuntimeException e) {
            throw new Failure(Reason.DENIED);
        }
        throw new Failure(Reason.DENIED);
    }

    private static final class Result<T> {
        private int status;
        private Long tokens;
        private T value;
        private long delay = -1;

        private void read(HttpClient http, Attempt attempt, String key, byte[] bytes, long expiry, Decode<T> decode)
                throws InterruptedException, Failure {
            boolean embed = attempt.role() == Role.EMBEDDING;
            var uri = URI.create(BASE + (embed ? "embeddings" : "rerank"));
            // Leave time for settlement within the same operation deadline.
            var reply = ProviderHttp.send(http, uri, key, bytes, expiry - 200, embed ? 8 << 20 : 256 << 10);
            status = reply.statusCode();
            if (status == 429) delay = retryDelay(reply);
            if (status != 200) return;
            JsonNode response = ProviderHttp.parse(reply);
            var usage = response.path("usage").path("total_tokens");
            if (usage.isIntegralNumber() && usage.canConvertToLong() && usage.longValue() > 0) tokens = usage.longValue();
            if (response.has("model") && !attempt.model().equals(response.path("model").textValue())) {
                throw new Failure(Reason.FORMAT);
            }
            try {
                value = decode.checked(response);
            } catch (IOException | RuntimeException e) {
                throw new Failure(Reason.FORMAT);
            }
        }

        private static long retryDelay(HttpResponse<?> response) {
            String after = response.headers().firstValue("Retry-After").orElse("0");
            return after.matches("[0-5]") ? Math.max(100, Long.parseLong(after) * 1000) : -1;
        }

        private Receipt receipt(Attempt attempt) {
            return new Receipt(attempt.requestId(), attempt.attemptId(),
                    value == null ? Outcome.FAILURE : Outcome.SUCCESS, status, tokens);
        }
    }

    private static Reason reason(int status) {
        return switch (status) {
            case 401, 403 -> Reason.CREDENTIAL;
            case 402 -> Reason.QUOTA;
            case 429 -> Reason.RATE_LIMIT;
            default -> status >= 500 ? Reason.SERVICE : Reason.BAD_REQUEST;
        };
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
