package dev.docindex.app.pg;

import dev.docindex.app.*;
import dev.docindex.app.jdbc.*;

import dev.docindex.task.TaskStore;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresIngestRequests;
import dev.docindex.store.postgres.PostgresIndexWork;

/** Translate storage rows at the PostgreSQL adapter boundary. */
final class PostgresMapping {
    private PostgresMapping() {}

    static TaskStore.CollectionProfile task(PostgresCollections.CollectionProfile v) {
        return new TaskStore.CollectionProfile(
                v.id(), v.namespace(), v.name(), v.modelId(),
                v.modelDigest(), v.dimensions(), v.profileHash(), v.maxInputTokens());
    }

    static TaskStore.SearchHit task(PostgresCollections.SearchHit v) {
        return new TaskStore.SearchHit(
                v.chunkId(), v.sourceKey(), v.generation(), v.ordinal(),
                v.content(), v.provenanceJson(), v.cosineDistance());
    }

    static TaskStore.IngestResult task(PostgresIngestRequests.IngestResult v) {
        return new TaskStore.IngestResult(
                v.status(), v.sourceId(), v.generation(), v.jobId());
    }

    static TaskStore.JobInfo task(PostgresIngestRequests.JobInfo v) {
        return new TaskStore.JobInfo(
                v.id(), v.sourceId(), v.sourceKey(), v.collection(),
                v.generation(), v.dispatchSeq(), v.status(), v.errorCode(),
                v.deliveryStatus(), v.active(), v.deliveryAttempts(), v.lastDeliveryError(),
                v.artifactRef(), v.qualityReportSha256(), v.completedChunks(), v.chunkCount(),
                v.stage(), v.queueSnapshot(), v.recoveries());
    }

    static TaskStore.Review task(PostgresIndexWork.Review v) {
        return new TaskStore.Review(
                v.jobId(), v.generation(), v.qualityReportSha256(), TaskStore.Decision.valueOf(v.decision().name()),
                v.actor(), v.requestKey(), v.reason(), v.dispatchSeq(),
                v.createdAt());
    }

    static TaskStore.Recovery task(PostgresIndexWork.Recovery v) {
        return new TaskStore.Recovery(
                v.jobId(), v.dispatchSeq(), v.reason(), v.remaining());
    }

    static TaskStore.Deletion task(PostgresIngestRequests.Deletion v) {
        return new TaskStore.Deletion(
                v.status(), v.sourceId(), v.revision());
    }
}
