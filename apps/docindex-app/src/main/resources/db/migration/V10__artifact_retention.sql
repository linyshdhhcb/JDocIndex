ALTER TABLE docindex.di_generation
    ADD COLUMN gc_started_at timestamptz,
    ADD COLUMN purged_at timestamptz,
    ADD CONSTRAINT di_retention_state CHECK (
        (gc_started_at IS NULL AND purged_at IS NULL)
        OR (gc_started_at IS NOT NULL AND state IN ('RETIRED','ABANDONED'))
    );
CREATE INDEX di_retention_candidates ON docindex.di_generation(collection_id,state)
    WHERE purged_at IS NULL AND state IN ('RETIRED','ABANDONED');

CREATE VIEW docindex.di_artifact AS
SELECT g.source_id,g.generation,g.collection_id,j.id AS job_id,g.snapshot_ref,g.input_name,g.input_bytes,
       g.input_hash,g.pipeline_hash,p.artifact_ref,p.manifest_hash,p.quality_hash,p.manifest_version,
       g.gc_started_at,g.purged_at
FROM docindex.di_generation g JOIN docindex.di_job j USING(source_id,generation)
LEFT JOIN docindex.di_checkpoint p ON p.job_id=j.id;
