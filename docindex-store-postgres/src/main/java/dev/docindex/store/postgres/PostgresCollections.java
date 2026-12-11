package dev.docindex.store.postgres;

import com.pgvector.PGvector;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Collection identity and the active-only index reader. */
public final class PostgresCollections {
    private static final String FIND = """
            SELECT id, embedding_profile->>'modelId', embedding_profile->>'modelDigest',
                   dimensions, profile_hash
            FROM docindex.di_collection WHERE namespace = ? AND name = ?
            """;
    private static final String CREATE = """
            INSERT INTO docindex.di_collection (id, namespace, name, embedding_profile, dimensions, profile_hash)
            VALUES (?, ?, ?, jsonb_build_object('provider', 'ollama', 'modelId', CAST(? AS text),
                     'modelDigest', CAST(? AS text), 'distanceMetric', 'cosine', 'profileVersion', 1,
                     'documentTemplateVersion', 'heading-text-v1', 'queryTemplateVersion', 'identity-v1'), ?, ?)
            ON CONFLICT (namespace, name) DO NOTHING
            """;
    private static final String SEARCH = """
            WITH visible AS MATERIALIZED (
                SELECT c.id, s.source_key, c.generation, c.ordinal, c.content, c.provenance, c.embedding
                FROM docindex.di_chunk c
                JOIN docindex.di_source s ON s.id = c.source_id AND s.collection_id = c.collection_id
                JOIN docindex.di_collection k ON k.id = c.collection_id
                WHERE k.namespace = ? AND k.id = ? AND c.profile_hash = ? AND c.dimensions = ?
                    AND s.deleted_at IS NULL AND s.active_generation = c.generation
            )
            SELECT id, source_key, generation, ordinal, content, provenance::text,
                   embedding OPERATOR(public.<=>) CAST(? AS public.vector) AS distance
            FROM visible
            ORDER BY distance, source_key, ordinal
            LIMIT ?
            """;

    private final DataSource dataSource;

    public PostgresCollections(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    public CollectionProfile create(String namespace, String name, String modelId, String digest, int dimensions)
            throws SQLException {
        requireName(namespace, "Namespace");
        requireName(name, "Collection name");
        requireName(modelId, "Model ID");
        if (digest == null || !digest.matches("(?:sha256:)?[0-9a-f]{64}") || dimensions < 1 || dimensions > 16000) {
            throw new IllegalArgumentException("Invalid model digest or dimension");
        }
        String profileHash = PostgresHashes.hash("ollama", "cosine", "1", "heading-text-v1", "identity-v1",
                modelId, digest, Integer.toString(dimensions));
        try (var connection = dataSource.getConnection()) {
            try (var insert = connection.prepareStatement(CREATE)) {
                insert.setObject(1, UUID.randomUUID());
                insert.setString(2, namespace);
                insert.setString(3, name);
                insert.setString(4, modelId);
                insert.setString(5, digest);
                insert.setInt(6, dimensions);
                insert.setString(7, profileHash);
                insert.executeUpdate();
            }
            var stored = find(connection, namespace, name).orElseThrow();
            if (!profileHash.equals(stored.profileHash())) {
                throw new IllegalArgumentException("Collection already uses a different embedding profile");
            }
            return stored;
        }
    }

    public CollectionProfile require(String namespace, String name) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            return find(connection, namespace, name)
                    .orElseThrow(() -> new IllegalArgumentException("Collection does not exist in this namespace"));
        }
    }

    private static Optional<CollectionProfile> find(Connection connection, String namespace, String name)
            throws SQLException {
        try (var query = connection.prepareStatement(FIND)) {
            query.setString(1, namespace);
            query.setString(2, name);
            try (var row = query.executeQuery()) {
                return row.next() ? Optional.of(new CollectionProfile(row.getObject(1, UUID.class), namespace, name,
                        row.getString(2), row.getString(3), row.getInt(4), row.getString(5))) : Optional.empty();
            }
        }
    }

    public List<SearchHit> search(CollectionProfile collection, List<Float> queryVector, int limit) throws SQLException {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Search limit must be between 1 and 100");
        }
        var vector = vector(queryVector, collection.dimensions());
        try (var connection = dataSource.getConnection()) {
            PGvector.registerTypes(connection);
            try (var query = connection.prepareStatement(SEARCH)) {
                query.setString(1, collection.namespace());
                query.setObject(2, collection.id());
                query.setString(3, collection.profileHash());
                query.setInt(4, collection.dimensions());
                query.setObject(5, vector);
                query.setInt(6, limit);
                try (var rows = query.executeQuery()) {
                    var hits = new ArrayList<SearchHit>();
                    while (rows.next()) {
                        hits.add(new SearchHit(rows.getString(1), rows.getString(2), rows.getLong(3), rows.getInt(4),
                                rows.getString(5), rows.getString(6), rows.getDouble(7)));
                    }
                    return List.copyOf(hits);
                }
            }
        }
    }

    static PGvector vector(List<Float> values, int dimensions) {
        if (dimensions < 1 || values.size() != dimensions) {
            throw new IllegalArgumentException("Vector has the wrong dimension");
        }
        float[] coordinates = new float[dimensions];
        boolean nonzero = false;
        for (int index = 0; index < dimensions; index++) {
            Float value = values.get(index);
            if (value == null || !Float.isFinite(value)) {
                throw new IllegalArgumentException("Vector must contain finite coordinates");
            }
            coordinates[index] = value;
            nonzero |= value != 0.0f;
        }
        if (!nonzero) {
            throw new IllegalArgumentException("Cosine search requires a nonzero vector");
        }
        return new PGvector(coordinates);
    }

    static void requireName(String value, String label) {
        if (value == null || value.isBlank() || value.length() > 256 || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(label + " must contain 1 to 256 characters");
        }
    }

    public record CollectionProfile(UUID id, String namespace, String name, String modelId, String modelDigest,
                                    int dimensions, String profileHash) {
    }

    public record SearchHit(String chunkId, String sourceKey, long generation, int ordinal, String content,
                            String provenanceJson, double cosineDistance) {
    }
}
