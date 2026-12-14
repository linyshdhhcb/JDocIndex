CREATE TABLE docindex.di_recovery (
    namespace text NOT NULL,
    request_key text NOT NULL,
    job_id uuid NOT NULL REFERENCES docindex.di_job(id),
    actor text NOT NULL,
    reason text NOT NULL,
    dispatch_seq bigint NOT NULL,
    remaining integer NOT NULL CHECK (remaining BETWEEN 0 AND 2),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (namespace,request_key),
    UNIQUE (job_id,dispatch_seq)
);

ALTER TABLE docindex.di_checkpoint ADD COLUMN stage text NOT NULL DEFAULT 'FROZEN',
    ADD COLUMN pipeline_hash text, ADD COLUMN generation bigint, ADD COLUMN manifest_version int NOT NULL DEFAULT 1;
UPDATE docindex.di_checkpoint p SET pipeline_hash = g.pipeline_hash, generation = j.generation,
    stage = CASE WHEN g.published_at IS NOT NULL THEN 'PUBLISHED' WHEN completed_chunks > 0 THEN 'EMBEDDING'
                 WHEN EXISTS (SELECT FROM docindex.di_review r WHERE r.job_id = j.id AND decision='APPROVE')
                 THEN 'APPROVED' ELSE 'FROZEN' END
FROM docindex.di_job j JOIN docindex.di_generation g USING (source_id,generation)
WHERE j.id = p.job_id;
ALTER TABLE docindex.di_checkpoint ALTER COLUMN pipeline_hash SET NOT NULL,
    ALTER COLUMN generation SET NOT NULL, ADD CONSTRAINT di_checkpoint_stage
    CHECK (stage IN ('FROZEN','APPROVED','EMBEDDING','PUBLISHED'));
