ALTER TABLE docindex.di_request
    ALTER COLUMN generation DROP NOT NULL,
    ADD COLUMN deletion_revision bigint,
    DROP CONSTRAINT di_request_result_check,
    ADD CONSTRAINT di_request_operation CHECK (
        (operation = 'INGEST' AND generation IS NOT NULL AND deletion_revision IS NULL
            AND result IN ('ACCEPTED', 'UNCHANGED'))
        OR (operation = 'DELETE' AND generation IS NULL AND deletion_revision IS NOT NULL
            AND deletion_revision > 0 AND result = 'DELETED')
    ),
    ADD FOREIGN KEY (source_id) REFERENCES docindex.di_source(id);

-- A replaced review no longer has a scheduler execution to finish it.
WITH expired AS (
    UPDATE docindex.di_job j SET business_status = 'SUPERSEDED', updated_at = now()
    FROM docindex.di_source s WHERE s.id = j.source_id AND s.revision > j.generation
        AND j.business_status IN ('ACCEPTED','RUNNING','REVIEW_REQUIRED')
    RETURNING j.source_id, j.generation
)
UPDATE docindex.di_generation g SET state = 'ABANDONED' FROM expired e
WHERE g.source_id = e.source_id AND g.generation = e.generation AND g.state = 'BUILDING';
