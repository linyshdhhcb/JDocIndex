CREATE TABLE docindex.di_collection (
    id uuid PRIMARY KEY,
    namespace text NOT NULL CHECK (namespace <> ''),
    name text NOT NULL CHECK (name <> ''),
    embedding_profile jsonb NOT NULL CHECK (jsonb_typeof(embedding_profile) = 'object'),
    profile_hash text NOT NULL CHECK (profile_hash ~ '^[0-9a-f]{64}$'),
    dimensions integer NOT NULL CHECK (dimensions BETWEEN 1 AND 16000),
    UNIQUE (namespace, name),
    UNIQUE (id, profile_hash, dimensions)
);

CREATE TABLE docindex.di_source (
    id uuid PRIMARY KEY,
    collection_id uuid NOT NULL REFERENCES docindex.di_collection (id),
    source_key text NOT NULL CHECK (source_key <> ''),
    revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0),
    active_generation bigint CHECK (active_generation <= revision),
    deleted_at timestamptz,
    UNIQUE (collection_id, source_key),
    UNIQUE (id, collection_id)
);

CREATE TABLE docindex.di_generation (
    source_id uuid NOT NULL,
    collection_id uuid NOT NULL,
    generation bigint NOT NULL CHECK (generation > 0),
    snapshot_ref text NOT NULL CHECK (snapshot_ref <> ''),
    input_hash text NOT NULL CHECK (input_hash ~ '^[0-9a-f]{64}$'),
    input_bytes bigint NOT NULL CHECK (input_bytes >= 0),
    input_name text NOT NULL CHECK (input_name <> ''),
    metadata_hash text NOT NULL CHECK (metadata_hash ~ '^[0-9a-f]{64}$'),
    pipeline_hash text NOT NULL CHECK (pipeline_hash ~ '^[0-9a-f]{64}$'),
    state text NOT NULL DEFAULT 'BUILDING' CHECK (state IN ('BUILDING', 'PUBLISHED', 'RETIRED', 'ABANDONED')),
    manifest_hash text CHECK (manifest_hash ~ '^[0-9a-f]{64}$'),
    published_at timestamptz,
    retired_at timestamptz,
    PRIMARY KEY (source_id, generation),
    UNIQUE (source_id, collection_id, generation),
    FOREIGN KEY (source_id, collection_id) REFERENCES docindex.di_source (id, collection_id),
    CHECK ((state IN ('PUBLISHED', 'RETIRED')) = (published_at IS NOT NULL)),
    CHECK ((state = 'RETIRED') = (retired_at IS NOT NULL)),
    CHECK (published_at IS NULL OR manifest_hash IS NOT NULL)
);

ALTER TABLE docindex.di_source ADD CONSTRAINT di_source_active_generation_fk
    FOREIGN KEY (id, active_generation) REFERENCES docindex.di_generation (source_id, generation);

CREATE TABLE docindex.di_job (
    id uuid PRIMARY KEY,
    source_id uuid NOT NULL,
    generation bigint NOT NULL,
    dispatch_seq bigint NOT NULL CHECK (dispatch_seq > 0),
    active_task_instance text NOT NULL,
    active_attempt_token uuid,
    active_claim_version bigint,
    active_picked_by text,
    business_status text NOT NULL DEFAULT 'ACCEPTED'
        CHECK (business_status IN ('ACCEPTED', 'RUNNING', 'REVIEW_REQUIRED', 'PUBLISHED',
                                   'FAILED', 'CANCELLED', 'SUPERSEDED')),
    cancel_requested boolean NOT NULL DEFAULT false,
    error_code text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (source_id, generation),
    FOREIGN KEY (source_id, generation) REFERENCES docindex.di_generation (source_id, generation),
    CHECK ((active_attempt_token IS NULL) = (active_claim_version IS NULL)),
    CHECK ((active_attempt_token IS NULL) = (active_picked_by IS NULL))
);

CREATE TABLE docindex.di_request (
    namespace text NOT NULL,
    operation text NOT NULL,
    idempotency_key text NOT NULL,
    request_hash text NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    source_id uuid NOT NULL,
    generation bigint NOT NULL,
    job_id uuid REFERENCES docindex.di_job (id),
    result text NOT NULL CHECK (result IN ('ACCEPTED', 'UNCHANGED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (namespace, operation, idempotency_key),
    FOREIGN KEY (source_id, generation) REFERENCES docindex.di_generation (source_id, generation),
    CHECK ((result = 'ACCEPTED') = (job_id IS NOT NULL))
);

CREATE TABLE docindex.di_outbox (
    job_id uuid NOT NULL REFERENCES docindex.di_job (id),
    dispatch_seq bigint NOT NULL CHECK (dispatch_seq > 0),
    task_instance text NOT NULL UNIQUE,
    delivery_status text NOT NULL DEFAULT 'PENDING' CHECK (delivery_status IN ('PENDING', 'DELIVERED', 'CLOSED')),
    delivery_token uuid,
    claim_until timestamptz,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    last_error text,
    PRIMARY KEY (job_id, dispatch_seq),
    CHECK ((delivery_token IS NULL) = (claim_until IS NULL)),
    CHECK (delivery_status = 'PENDING' OR delivery_token IS NULL)
);

CREATE INDEX di_outbox_pending_idx ON docindex.di_outbox (next_attempt_at, job_id, dispatch_seq)
    WHERE delivery_status = 'PENDING';
