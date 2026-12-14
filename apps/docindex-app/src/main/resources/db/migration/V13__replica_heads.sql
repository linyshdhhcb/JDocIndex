ALTER TABLE docindex.di_generation ADD COLUMN artifact_source text;
CREATE OR REPLACE VIEW docindex.di_artifact AS
SELECT g.source_id,g.generation,g.collection_id,j.id AS job_id,g.snapshot_ref,g.input_name,g.input_bytes,
       g.input_hash,g.pipeline_hash,p.artifact_ref,p.manifest_hash,p.quality_hash,p.manifest_version,
       g.gc_started_at,g.purged_at,coalesce(g.artifact_source,g.source_id::text) AS artifact_source
FROM docindex.di_generation g JOIN docindex.di_job j USING(source_id,generation)
LEFT JOIN docindex.di_checkpoint p ON p.job_id=j.id;

CREATE TABLE docindex.di_replica_head (
    source_id uuid PRIMARY KEY REFERENCES docindex.di_source(id),
    origin uuid NOT NULL,
    revision bigint NOT NULL,
    active_job uuid
);
