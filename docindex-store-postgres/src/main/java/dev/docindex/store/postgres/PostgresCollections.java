package dev.docindex.store.postgres;

import com.pgvector.PGvector;
import dev.docindex.api.EmbeddingText;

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
                   dimensions, profile_hash, (embedding_profile->>'maxInputTokens')::integer,
                   embedding_profile->>'documentTemplateVersion', embedding_profile->>'queryTemplateVersion',
                   (embedding_profile->>'profileVersion')::integer, embedding_profile->>'tokenizer',
                   embedding_profile->>'normalization', embedding_profile->>'provider', embedding_profile->>'distanceMetric'
            FROM docindex.di_collection WHERE namespace = ? AND name = ?
            """;
    private static final String CREATE = """
            INSERT INTO docindex.di_collection (id, namespace, name, embedding_profile, dimensions, profile_hash)
            VALUES (?, ?, ?, jsonb_build_object('provider', CAST(? AS text), 'modelId', CAST(? AS text),
                     'modelDigest', CAST(? AS text), 'distanceMetric', 'cosine', 'profileVersion', 2,
                     'documentTemplateVersion', CAST(? AS text), 'queryTemplateVersion', CAST(? AS text),
                     'tokenizer', CAST(? AS text), 'normalization', 'none', 'maxInputTokens', CAST(? AS int),
                     'dimensions', CAST(? AS int)), ?, ?)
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
                    AND (CAST(? AS boolean) <> (s.source_key = ANY(CAST(? AS text[]))))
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
        return create(namespace, name, modelId, digest, dimensions, null);
    }

    public CollectionProfile create(String namespace, String name, String modelId, String digest, int dimensions,
                                    Integer maxInputTokens) throws SQLException {
        return create(namespace, name, modelId, digest, dimensions, maxInputTokens, "ollama");
    }

    public CollectionProfile create(String namespace, String name, String modelId, String digest, int dimensions,
                                    Integer maxInputTokens, String provider) throws SQLException {
        if (!List.of("ollama", "openai", "local", "custom").contains(provider)) {
            throw new IllegalArgumentException("Unknown embedding provider");
        }
        if (maxInputTokens != null && maxInputTokens <= 0) {
            throw new IllegalArgumentException("Model token limit must be positive");
        }
        requireName(namespace, "Namespace");
        requireName(name, "Collection name");
        requireName(modelId, "Model ID");
        if (digest == null || !digest.matches("(?:sha256:)?[0-9a-f]{64}") || dimensions < 1 || dimensions > 16000) {
            throw new IllegalArgumentException("Invalid model digest or dimension");
        }
        String profileHash = profileHash(provider, modelId, digest, dimensions, maxInputTokens);
        try (var connection = dataSource.getConnection()) {
            try (var insert = connection.prepareStatement(CREATE)) {
                insert.setObject(1, UUID.randomUUID());
                insert.setString(2, namespace);
                insert.setString(3, name);
                insert.setString(4, provider);
                insert.setString(5, modelId);
                insert.setString(6, digest);
                insert.setString(7, EmbeddingText.DOCUMENT);
                insert.setString(8, EmbeddingText.QUERY);
                insert.setString(9, EmbeddingText.ESTIMATOR);
                insert.setObject(10, maxInputTokens, java.sql.Types.INTEGER);
                insert.setInt(11, dimensions);
                insert.setInt(12, dimensions);
                insert.setString(13, profileHash);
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
                if (!row.next()) {
                    return Optional.empty();
                }
                var profile = new CollectionProfile(row.getObject(1, UUID.class), namespace, name, row.getString(2),
                        row.getString(3), row.getInt(4), row.getString(5), row.getObject(6, Integer.class));
                profile.verify(row.getString(7), row.getString(8), row.getInt(9), row.getString(10),
                        row.getString(11), row.getString(12), row.getString(13));
                return Optional.of(profile);
            }
        }
    }

    public List<SearchHit> search(CollectionProfile collection, List<Float> queryVector, int limit) throws SQLException {
        return search(collection, queryVector, limit, true, List.of());
    }

    public List<SearchHit> search(CollectionProfile collection, List<Float> queryVector, int limit,
                                  boolean allowDefault, List<String> exceptions) throws SQLException {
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
                query.setBoolean(5, allowDefault);
                query.setArray(6, connection.createArrayOf("text", exceptions.toArray()));
                query.setObject(7, vector);
                query.setInt(8, limit);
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

    public static String profileHash(String provider, String model, String digest, int dimensions, Integer maxTokens) {
        return PostgresHashes.hash(provider, "cosine", "2", EmbeddingText.DOCUMENT, EmbeddingText.QUERY,
                model, digest, Integer.toString(dimensions), EmbeddingText.ESTIMATOR, "none", String.valueOf(maxTokens));
    }

    public record CollectionProfile(UUID id, String namespace, String name, String modelId, String modelDigest,
                                    int dimensions, String profileHash, Integer maxInputTokens) {
        public boolean usesProvider(String provider) {
            return profileHash.equals(PostgresCollections.profileHash(provider, modelId, modelDigest, dimensions, maxInputTokens))
                    || ("ollama".equals(provider) && profileHash.equals(PostgresHashes.hash("ollama", "cosine", "1",
                    EmbeddingText.DOCUMENT, EmbeddingText.QUERY, modelId, modelDigest, Integer.toString(dimensions))));
        }

        void verify(String document, String query, int version, String tokenizer, String normalization,
                    String provider, String distance) {
            String expected = version == 1
                    ? PostgresHashes.hash("ollama", "cosine", "1", EmbeddingText.DOCUMENT, EmbeddingText.QUERY,
                            modelId, modelDigest, Integer.toString(dimensions))
                    : PostgresCollections.profileHash(provider, modelId, modelDigest, dimensions, maxInputTokens);
            if (!EmbeddingText.DOCUMENT.equals(document) || !EmbeddingText.QUERY.equals(query)
                    || !List.of("ollama", "openai", "local", "custom").contains(provider)
                    || version == 1 && !"ollama".equals(provider)
                    || !"cosine".equals(distance) || !profileHash.equals(expected)
                    || version == 1 && maxInputTokens != null
                    || version != 1 && (version != 2 || !EmbeddingText.ESTIMATOR.equals(tokenizer)
                    || !"none".equals(normalization))) {
                throw new IllegalArgumentException("Incompatible or changed embedding profile");
            }
        }
    }

    public record SearchHit(String chunkId, String sourceKey, long generation, int ordinal, String content,
                            String provenanceJson, double cosineDistance) {
    }
}
