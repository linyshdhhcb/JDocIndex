package dev.docindex.task;

import dev.docindex.api.EmbeddingText;
import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Namespace-bound transactional task operations. Implementations own no caller resources. */
public interface TaskStore {
    @FunctionalInterface
    interface Source { InputStream open() throws IOException; }
    enum Decision { APPROVE, REJECT }
    public record CollectionProfile(UUID id, String namespace, String name, String modelId, String modelDigest,
                                    int dimensions, String profileHash, Integer maxInputTokens) {
        public boolean usesProvider(String provider) {
            return profileHash.equals(TaskHashes.profileHash(provider, modelId, modelDigest, dimensions, maxInputTokens))
                    || ("ollama".equals(provider) && profileHash.equals(TaskHashes.hash("ollama", "cosine", "1",
                    EmbeddingText.DOCUMENT, EmbeddingText.QUERY, modelId, modelDigest, Integer.toString(dimensions))));
        }
    }
    public record SearchHit(String chunkId, String sourceKey, long generation, int ordinal, String content,
                            String provenanceJson, double cosineDistance) {}
    public record IngestResult(String status, UUID sourceId, long generation, UUID jobId) {}
    public record JobInfo(UUID id, UUID sourceId, String sourceKey, String collection, long generation,
                          long dispatchSeq, String status, String errorCode, String deliveryStatus, boolean active,
                          int deliveryAttempts, String lastDeliveryError, String artifactRef, String qualityReportSha256,
                          int completedChunks, int chunkCount, String stage, String queueSnapshot, int recoveries) {}
    public record Review(UUID jobId, long generation, String qualityReportSha256, Decision decision, String actor,
                         String requestKey, String reason, Long dispatchSeq, String createdAt) {}
    public record Recovery(UUID jobId, long dispatchSeq, String reason, int remaining) {}
    public record Deletion(String status, UUID sourceId, long revision) {}

    CollectionProfile create(String name) throws SQLException, IOException, InterruptedException;
    IngestResult submit(String collection, String key, String request, String name, Source source)
            throws IOException, SQLException;
    JobInfo info(UUID id) throws SQLException;
    String cancel(UUID id) throws SQLException;
    Recovery retry(UUID id, String request, String actor) throws SQLException;
    java.util.Optional<Review> decision(UUID id) throws SQLException;
    Review review(UUID id, String hash, String actor, String request, boolean approve, String reason) throws SQLException;
    Deletion delete(String collection, String key, String request) throws SQLException;
    List<SearchHit> search(String name, String query, int limit) throws SQLException, IOException, InterruptedException;
}
