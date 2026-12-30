package dev.docindex.cli;

import dev.docindex.app.jdbc.IndexPipeline;
import dev.docindex.app.jdbc.JobEmbeddings;
import dev.docindex.http.json.SiliconFlow;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.task.TaskHashes;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A pinned cloud profile can be read offline. Only an explicit creation may probe synthetic text. */
final class CloudEmbeddings implements JobEmbeddings {
    private final Profile expected;
    private final EmbeddingModel frozen;
    private final SiliconFlow probe;

    static boolean selected(Map<String, String> env) {
        return SiliconFlow.EMBEDDING.equals(env.get("DOCINDEX_EMBEDDING_MODEL"))
                && "openai".equals(env.get("DOCINDEX_EMBEDDING_PROVIDER"));
    }

    static JobEmbeddings open(HttpClient http, Map<String, String> env, boolean create) {
        if (!selected(env) || !"legacy".equals(env.getOrDefault("DOCINDEX_EVIDENCE_PROFILE", "legacy"))) {
            throw new IllegalArgumentException("wrong model or unsupported evidence profile");
        }
        try {
            String version = IndexPipeline.fromEnvironment().version();
            return new CloudEmbeddings(http, env, version, create);
        } catch (IOException e) {
            throw new IllegalArgumentException("invalid local parser configuration");
        }
    }

    private CloudEmbeddings(HttpClient http, Map<String, String> env, String pipeline, boolean create) {
        String base = env.get("DOCINDEX_EMBEDDING_URL");
        String revision = env.getOrDefault("DOCINDEX_EMBEDDING_REVISION", "");
        if (!(SiliconFlow.BASE.equals(base) || SiliconFlow.BASE.equals(base + "/"))
                || !revision.matches("[a-zA-Z0-9_.:/-]{1,180}")) {
            throw new IllegalArgumentException("fixed origin and traceable model revision required");
        }
        int size = IndexCommands.number(env, "DIMENSIONS", 0, 1, 65536);
        int batch = IndexCommands.number(env, "BATCH", 1, 1, 16);
        IndexCommands.number(env, "RPS", 0, 0, 1_000_000);
        String digest = "sha256:" + TaskHashes.hash("siliconflow-text-v1", SiliconFlow.BASE, SiliconFlow.EMBEDDING,
                revision, pipeline, "encoding-float");
        expected = new Profile(SiliconFlow.EMBEDDING, digest, size);
        String hash = TaskHashes.profileHash(provider(), expected.modelId(), digest, size, null);
        String approved = env.getOrDefault("DOCINDEX_EMBEDDING_PROFILE_HASH", "");
        if ((!create || !approved.isBlank()) && !hash.equals(approved)) {
            throw new IllegalArgumentException("missing or changed approved embedding profile");
        }
        frozen = new EmbeddingModel("openai:" + hash, size, batch, _ -> {
            throw new SecurityException("query embedding requires a new query authorization");
        });
        probe = create ? authorizedProbe(http, env) : null;
    }

    private static SiliconFlow authorizedProbe(HttpClient http, Map<String, String> env) {
        var tickets = new ArrayDeque<UUID>();
        for (String suffix : List.of("_PERMIT_ID", "_RETRY_PERMIT_ID")) {
            var value = env.get("DOCINDEX_EMBEDDING" + suffix);
            if (!tickets.isEmpty() && (value == null || value.isBlank())) continue;
            try {
                var ticket = UUID.fromString(value);
                if (!ticket.toString().equals(value) || tickets.contains(ticket)) throw new IllegalArgumentException();
                tickets.add(ticket);
            } catch (IllegalArgumentException | NullPointerException invalid) {
                throw new IllegalArgumentException("distinct synthetic probe permission required");
            }
        }
        return new SiliconFlow(http, env, Instant.now().plusSeconds(20), tickets::poll);
    }

    public String provider() { return "openai"; }
    public boolean readOnly() { return true; }

    public Profile probe(String name) throws IOException, InterruptedException {
        if (!expected.modelId().equals(name) || probe == null) throw new IOException("explicit approved probe required");
        probe.embed(List.of(SiliconFlow.PROBE), expected.dimensions());
        return expected;
    }

    public void verifyProfile(Profile profile) throws IOException {
        if (!expected.equals(profile)) throw new IOException("embedding profile mismatch");
    }

    public EmbeddingModel portable(Profile profile) {
        if (!expected.equals(profile)) throw new IllegalArgumentException("embedding profile mismatch");
        return frozen;
    }

    public Batch embedMeasured(Profile profile, List<String> input) {
        throw new SecurityException("cloud indexing is paused");
    }
}
