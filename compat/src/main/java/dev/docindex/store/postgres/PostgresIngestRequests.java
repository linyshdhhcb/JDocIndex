package dev.docindex.store.postgres;
import dev.docindex.api.EmbeddingText;

import java.util.UUID;

public final class PostgresIngestRequests {
    private PostgresIngestRequests() {}
    public record Deletion(String status, UUID sourceId, long revision) {}
    public record IngestResult(String status, UUID sourceId, long generation, UUID jobId) {
    }
    public record JobInfo(UUID id, UUID sourceId, String sourceKey, String collection, long generation,
                          long dispatchSeq, String status, String errorCode, String deliveryStatus, boolean active,
                          int deliveryAttempts, String lastDeliveryError, String artifactRef, String qualityReportSha256,
                          int completedChunks, int chunkCount, String stage, String queueSnapshot, int recoveries) {
    }

}
