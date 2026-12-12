CREATE TABLE docindex.di_scan (
    id uuid PRIMARY KEY,
    collection_id uuid NOT NULL REFERENCES docindex.di_collection(id),
    root_path text NOT NULL,
    scope text NOT NULL,
    key_rule text NOT NULL,
    prune_missing boolean NOT NULL,
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    status text NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING','COMPLETE','INCOMPLETE')),
    pruned integer NOT NULL DEFAULT 0,
    error_code text
);
CREATE INDEX di_scan_scope ON docindex.di_scan(collection_id,scope);
CREATE TABLE docindex.di_scan_file (
    scan_id uuid NOT NULL REFERENCES docindex.di_scan(id),
    relative_path text NOT NULL,
    source_key text NOT NULL,
    source_id uuid REFERENCES docindex.di_source(id),
    revision bigint,
    job_id uuid REFERENCES docindex.di_job(id),
    result text NOT NULL,
    PRIMARY KEY (scan_id,source_key)
);
CREATE INDEX di_scan_member ON docindex.di_scan_file(source_id,revision);
