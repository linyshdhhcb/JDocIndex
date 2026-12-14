CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;

CREATE TABLE docindex.di_chunk (
    collection_id uuid NOT NULL,
    source_id uuid NOT NULL,
    generation bigint NOT NULL,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    id text NOT NULL,
    content text NOT NULL CHECK (content <> ''),
    provenance jsonb NOT NULL CHECK (jsonb_typeof(provenance) = 'object'),
    embedding public.vector NOT NULL,
    dimensions integer NOT NULL CHECK (dimensions = public.vector_dims(embedding)),
    profile_hash text NOT NULL,
    PRIMARY KEY (source_id, generation, ordinal),
    UNIQUE (source_id, generation, id),
    FOREIGN KEY (source_id, collection_id, generation)
        REFERENCES docindex.di_generation (source_id, collection_id, generation),
    FOREIGN KEY (collection_id, profile_hash, dimensions)
        REFERENCES docindex.di_collection (id, profile_hash, dimensions)
);
