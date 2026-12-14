-- Source-local payloads keep revisions independently collectible.
CREATE FUNCTION docindex.payload_hash(text, public.vector) RETURNS bytea
    LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
    AS $$ SELECT sha256(sha256(convert_to($1, 'UTF8')) || public.vector_send($2)) $$;

CREATE TABLE docindex.di_chunk_payload (
    source_id uuid NOT NULL REFERENCES docindex.di_source(id),
    digest bytea NOT NULL,
    content text NOT NULL CHECK (content <> ''),
    embedding public.vector NOT NULL,
    dimensions integer NOT NULL CHECK (dimensions = public.vector_dims(embedding)),
    PRIMARY KEY (source_id, digest, dimensions),
    CHECK (digest = docindex.payload_hash(content, embedding))
);

ALTER TABLE docindex.di_chunk RENAME TO di_chunk_revision;
ALTER TABLE docindex.di_chunk_revision ADD COLUMN payload bytea;
UPDATE docindex.di_chunk_revision SET payload = docindex.payload_hash(content, embedding);
INSERT INTO docindex.di_chunk_payload
SELECT DISTINCT ON (source_id, payload, dimensions) source_id, payload, content, embedding, dimensions
FROM docindex.di_chunk_revision;

ALTER TABLE docindex.di_chunk_revision
    ALTER COLUMN payload SET NOT NULL,
    ADD FOREIGN KEY (source_id, payload, dimensions)
        REFERENCES docindex.di_chunk_payload(source_id, digest, dimensions),
    DROP COLUMN embedding, DROP COLUMN content;
CREATE INDEX di_chunk_reference ON docindex.di_chunk_revision(source_id, payload, dimensions);

CREATE VIEW docindex.di_chunk AS
    SELECT r.collection_id, r.source_id, r.generation, r.ordinal, r.id, p.content,
           r.provenance, p.embedding, r.dimensions, r.profile_hash
    FROM docindex.di_chunk_revision r JOIN docindex.di_chunk_payload p
        ON (r.source_id, r.payload, r.dimensions) = (p.source_id, p.digest, p.dimensions);

CREATE FUNCTION docindex.store_chunk() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    key_hash bytea := docindex.payload_hash(NEW.content, NEW.embedding);
BEGIN
    INSERT INTO docindex.di_chunk_payload (source_id, digest, content, embedding, dimensions)
    VALUES (NEW.source_id, key_hash, NEW.content, NEW.embedding, NEW.dimensions)
    ON CONFLICT (source_id, digest, dimensions) DO NOTHING;
    INSERT INTO docindex.di_chunk_revision
        (collection_id, source_id, generation, ordinal, id, provenance, dimensions, profile_hash, payload)
    VALUES (NEW.collection_id, NEW.source_id, NEW.generation, NEW.ordinal, NEW.id, NEW.provenance,
            NEW.dimensions, NEW.profile_hash, key_hash);
    RETURN NEW;
END
$$;
CREATE TRIGGER store_chunk INSTEAD OF INSERT ON docindex.di_chunk
    FOR EACH ROW EXECUTE FUNCTION docindex.store_chunk();
