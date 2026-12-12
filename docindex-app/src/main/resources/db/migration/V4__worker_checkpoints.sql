CREATE TABLE docindex.di_checkpoint (
    job_id uuid PRIMARY KEY REFERENCES docindex.di_job (id),
    artifact_ref text NOT NULL,
    manifest_hash text NOT NULL CHECK (manifest_hash ~ '^[0-9a-f]{64}$'),
    quality_hash text NOT NULL CHECK (quality_hash ~ '^[0-9a-f]{64}$'),
    chunk_count integer NOT NULL CHECK (chunk_count >= 0),
    completed_chunks integer NOT NULL DEFAULT 0 CHECK (completed_chunks BETWEEN 0 AND chunk_count),
    reviewable boolean NOT NULL,
    UNIQUE (job_id, quality_hash),
    CHECK (NOT reviewable OR chunk_count > 0)
);

CREATE TABLE docindex.di_review (
    job_id uuid PRIMARY KEY,
    quality_hash text NOT NULL,
    actor text NOT NULL,
    dispatch_seq bigint NOT NULL CHECK (dispatch_seq > 1),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (job_id, quality_hash) REFERENCES docindex.di_checkpoint (job_id, quality_hash)
);
