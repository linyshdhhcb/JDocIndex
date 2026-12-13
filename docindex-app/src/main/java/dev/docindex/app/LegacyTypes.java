package dev.docindex.app;

import dev.docindex.task.TaskStore;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresIngestRequests;
import dev.docindex.store.postgres.PostgresIndexWork;

/** Conversion boundary for existing binaries that reference nested store records. */
final class LegacyTypes {
    private LegacyTypes() {}

    static PostgresCollections.CollectionProfile legacy(TaskStore.CollectionProfile v) {
        return new PostgresCollections.CollectionProfile(
                v.id(), v.namespace(), v.name(), v.modelId(),
                v.modelDigest(), v.dimensions(), v.profileHash(), v.maxInputTokens());
    }

    static TaskStore.CollectionProfile task(PostgresCollections.CollectionProfile v) {
        return new TaskStore.CollectionProfile(
                v.id(), v.namespace(), v.name(), v.modelId(),
                v.modelDigest(), v.dimensions(), v.profileHash(), v.maxInputTokens());
    }

    static PostgresCollections.SearchHit legacy(TaskStore.SearchHit v) {
        return new PostgresCollections.SearchHit(
                v.chunkId(), v.sourceKey(), v.generation(), v.ordinal(),
                v.content(), v.provenanceJson(), v.cosineDistance());
    }

    static TaskStore.SearchHit task(PostgresCollections.SearchHit v) {
        return new TaskStore.SearchHit(
                v.chunkId(), v.sourceKey(), v.generation(), v.ordinal(),
                v.content(), v.provenanceJson(), v.cosineDistance());
    }

    static PostgresIngestRequests.IngestResult legacy(TaskStore.IngestResult v) {
        return new PostgresIngestRequests.IngestResult(
                v.status(), v.sourceId(), v.generation(), v.jobId());
    }

    static TaskStore.IngestResult task(PostgresIngestRequests.IngestResult v) {
        return new TaskStore.IngestResult(
                v.status(), v.sourceId(), v.generation(), v.jobId());
    }

    static PostgresIngestRequests.JobInfo legacy(TaskStore.JobInfo v) {
        return new PostgresIngestRequests.JobInfo(
                v.id(), v.sourceId(), v.sourceKey(), v.collection(),
                v.generation(), v.dispatchSeq(), v.status(), v.errorCode(),
                v.deliveryStatus(), v.active(), v.deliveryAttempts(), v.lastDeliveryError(),
                v.artifactRef(), v.qualityReportSha256(), v.completedChunks(), v.chunkCount(),
                v.stage(), v.queueSnapshot(), v.recoveries());
    }

    static TaskStore.JobInfo task(PostgresIngestRequests.JobInfo v) {
        return new TaskStore.JobInfo(
                v.id(), v.sourceId(), v.sourceKey(), v.collection(),
                v.generation(), v.dispatchSeq(), v.status(), v.errorCode(),
                v.deliveryStatus(), v.active(), v.deliveryAttempts(), v.lastDeliveryError(),
                v.artifactRef(), v.qualityReportSha256(), v.completedChunks(), v.chunkCount(),
                v.stage(), v.queueSnapshot(), v.recoveries());
    }

    static PostgresIndexWork.Review legacy(TaskStore.Review v) {
        return new PostgresIndexWork.Review(
                v.jobId(), v.generation(), v.qualityReportSha256(), PostgresIndexWork.Decision.valueOf(v.decision().name()),
                v.actor(), v.requestKey(), v.reason(), v.dispatchSeq(),
                v.createdAt());
    }

    static TaskStore.Review task(PostgresIndexWork.Review v) {
        return new TaskStore.Review(
                v.jobId(), v.generation(), v.qualityReportSha256(), TaskStore.Decision.valueOf(v.decision().name()),
                v.actor(), v.requestKey(), v.reason(), v.dispatchSeq(),
                v.createdAt());
    }

    static PostgresIndexWork.Recovery legacy(TaskStore.Recovery v) {
        return new PostgresIndexWork.Recovery(
                v.jobId(), v.dispatchSeq(), v.reason(), v.remaining());
    }

    static TaskStore.Recovery task(PostgresIndexWork.Recovery v) {
        return new TaskStore.Recovery(
                v.jobId(), v.dispatchSeq(), v.reason(), v.remaining());
    }

    static PostgresIngestRequests.Deletion legacy(TaskStore.Deletion v) {
        return new PostgresIngestRequests.Deletion(
                v.status(), v.sourceId(), v.revision());
    }

    static TaskStore.Deletion task(PostgresIngestRequests.Deletion v) {
        return new TaskStore.Deletion(
                v.status(), v.sourceId(), v.revision());
    }
}
