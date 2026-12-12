CREATE TABLE docindex.di_embedding_cache (
    collection_id uuid NOT NULL,
    profile_hash text NOT NULL,
    purpose text NOT NULL CHECK (purpose IN ('DOCUMENT','QUERY')),
    input_hash text NOT NULL CHECK (input_hash ~ '^[0-9a-f]{64}$'),
    embedding public.vector NOT NULL,
    dimensions integer NOT NULL CHECK (dimensions=public.vector_dims(embedding)),
    actual_tokens integer CHECK (actual_tokens >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(collection_id,profile_hash,purpose,input_hash),
    FOREIGN KEY(collection_id,profile_hash,dimensions)
        REFERENCES docindex.di_collection(id,profile_hash,dimensions)
);
