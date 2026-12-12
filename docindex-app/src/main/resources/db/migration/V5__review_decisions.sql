ALTER TABLE docindex.di_review
    ADD COLUMN namespace text,
    ADD COLUMN generation bigint,
    ADD COLUMN request_key text,
    ADD COLUMN decision text,
    ADD COLUMN reason text,
    ALTER COLUMN dispatch_seq DROP NOT NULL;

UPDATE docindex.di_review r
SET namespace = c.namespace, generation = j.generation, request_key = 'job:' || j.id, decision = 'APPROVE'
FROM docindex.di_job j
JOIN docindex.di_source s ON s.id = j.source_id
JOIN docindex.di_collection c ON c.id = s.collection_id
WHERE j.id = r.job_id;

ALTER TABLE docindex.di_review
    ALTER COLUMN namespace SET NOT NULL,
    ALTER COLUMN generation SET NOT NULL,
    ALTER COLUMN request_key SET NOT NULL,
    ALTER COLUMN decision SET NOT NULL,
    ADD CONSTRAINT di_review_identity UNIQUE (namespace, request_key),
    ADD CONSTRAINT di_review_generation CHECK (generation > 0),
    ADD CONSTRAINT di_review_decision CHECK (
        (decision = 'APPROVE' AND dispatch_seq IS NOT NULL)
        OR (decision = 'REJECT' AND dispatch_seq IS NULL AND reason IS NOT NULL AND length(trim(reason)) > 0)
    );
