CREATE TABLE docindex.di_publication_delta (
    source_id uuid NOT NULL REFERENCES docindex.di_source(id),
    revision bigint NOT NULL,
    previous_generation bigint,
    generation bigint,
    blocks_kept bigint NOT NULL,
    blocks_added bigint NOT NULL,
    blocks_removed bigint NOT NULL,
    PRIMARY KEY (source_id, revision)
);

-- Counting occurrences keeps duplicates and ignores ordinal-only moves.
CREATE FUNCTION docindex.record_delta() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO docindex.di_publication_delta
    SELECT NEW.id, NEW.revision, OLD.active_generation, NEW.active_generation,
           coalesce(sum(least(before_n, after_n)), 0),
           coalesce(sum(greatest(after_n - before_n, 0)), 0),
           coalesce(sum(greatest(before_n - after_n, 0)), 0)
    FROM (
        SELECT count(*) FILTER (WHERE generation = OLD.active_generation) AS before_n,
               count(*) FILTER (WHERE generation = NEW.active_generation) AS after_n
        FROM docindex.di_chunk_revision
        WHERE source_id = NEW.id AND generation IN (OLD.active_generation, NEW.active_generation)
        GROUP BY payload
    ) delta;
    RETURN NEW;
END
$$;

CREATE TRIGGER record_delta AFTER UPDATE ON docindex.di_source
    FOR EACH ROW WHEN (OLD.active_generation IS DISTINCT FROM NEW.active_generation
                       OR (OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL))
    EXECUTE FUNCTION docindex.record_delta();
