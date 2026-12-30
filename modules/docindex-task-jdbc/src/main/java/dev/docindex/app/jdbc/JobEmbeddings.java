package dev.docindex.app.jdbc;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.task.TaskStore.CollectionProfile;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Bound at composition time. A job can never select a network destination. */
public interface JobEmbeddings {
    record Profile(String modelId, String digest, int dimensions) {}
    record Batch(List<List<Float>> vectors, Integer actualTokens) {}
    final class TooLong extends IOException {}
    /** Only a positively identified embedding service outage is eligible for lexical recovery. */
    final class VectorUnavailable extends IOException {
        public VectorUnavailable() { super("VECTOR_UNAVAILABLE"); }
    }

    default boolean readOnly() { return false; }

    String provider();
    Profile probe(String name) throws IOException, InterruptedException;
    void verifyProfile(Profile profile) throws IOException, InterruptedException;
    Batch embedMeasured(Profile profile, List<String> input) throws IOException, InterruptedException;
    default Integer contextLength(Profile profile) throws IOException, InterruptedException { return null; }

    default Profile bind(CollectionProfile collection) throws IOException {
        if (!collection.usesProvider(provider())) throw new IOException("collection embedding provider mismatch");
        return new Profile(collection.modelId(), collection.modelDigest(), collection.dimensions());
    }

    default EmbeddingModel portable(Profile profile) {
        return new EmbeddingModel(provider() + ":" + profile.modelId() + ":" + profile.digest(),
                profile.dimensions(), 16, texts -> {
                    verifyProfile(profile);
                    return embedMeasured(profile, texts).vectors();
                });
    }

    static JobEmbeddings fixed(String provider, String name, EmbeddingModel model) {
        if (!List.of("openai", "local", "custom").contains(provider)) throw new IllegalArgumentException("provider");
        final Profile expected;
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(model.identity().getBytes(UTF_8));
            expected = new Profile(name, "sha256:" + HexFormat.of().formatHex(digest), model.dimensions());
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        return new JobEmbeddings() {
            public String provider() { return provider; }
            public EmbeddingModel portable(Profile profile) {
                if (!expected.equals(profile)) throw new IllegalArgumentException("collection model mismatch");
                return model;
            }
            public Profile probe(String requested) throws IOException, InterruptedException {
                if (!name.equals(requested)) throw new IOException("configured model mismatch");
                model.embed(List.of("dimension check"));
                return expected;
            }
            public void verifyProfile(Profile profile) throws IOException {
                if (!expected.equals(profile)) throw new IOException("collection embedding identity mismatch");
            }
            public Batch embedMeasured(Profile profile, List<String> input) throws IOException, InterruptedException {
                verifyProfile(profile);
                return new Batch(model.embed(input), null);
            }
        };
    }
}
