package dev.docindex.store.postgres;
import dev.docindex.api.EmbeddingText;

import java.util.UUID;

public final class PostgresIndexWork {
    private PostgresIndexWork() {}
    public enum Decision { APPROVE, REJECT }
    public record Review(UUID jobId, long generation, String qualityReportSha256, Decision decision, String actor,
                         String requestKey, String reason, Long dispatchSeq, String createdAt) {}
    public record Recovery(UUID jobId, long dispatchSeq, String reason, int remaining) {}

}
