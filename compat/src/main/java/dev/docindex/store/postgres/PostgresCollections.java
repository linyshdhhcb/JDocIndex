package dev.docindex.store.postgres;
import dev.docindex.api.EmbeddingText;

import java.util.UUID;

public final class PostgresCollections {
    private PostgresCollections() {}
    public record CollectionProfile(UUID id, String namespace, String name, String modelId, String modelDigest,
                                    int dimensions, String profileHash, Integer maxInputTokens) {
        public boolean usesProvider(String provider) {
            return profileHash.equals(dev.docindex.task.TaskHashes.profileHash(provider, modelId, modelDigest, dimensions, maxInputTokens))
                    || ("ollama".equals(provider) && profileHash.equals(dev.docindex.task.TaskHashes.hash("ollama", "cosine", "1",
                    EmbeddingText.DOCUMENT, EmbeddingText.QUERY, modelId, modelDigest, Integer.toString(dimensions))));
        }

    }
    public record SearchHit(String chunkId, String sourceKey, long generation, int ordinal, String content,
                            String provenanceJson, double cosineDistance) {
    }

}
