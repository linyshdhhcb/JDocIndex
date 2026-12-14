package dev.docindex.store.postgres;

import com.pgvector.PGvector;
import dev.docindex.store.postgres.PostgresCollections.CollectionProfile;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.docindex.store.postgres.PostgresIndexWork.bind;

/** Scoped by the collection UUID (which belongs to a single namespace) and the complete model profile. */
public final class PostgresEmbeddingCache {
    public enum Purpose { DOCUMENT, QUERY }
    public record Value(List<Float> vector, Integer actualTokens) {
        public Value {
            vector = List.copyOf(vector);
        }
    }

    private final DataSource db;

    public PostgresEmbeddingCache(DataSource db) {
        this.db = db;
    }

    public Map<String, Value> lookup(CollectionProfile profile, Purpose purpose, List<String> hashes)
            throws SQLException {
        var result = new HashMap<String, Value>();
        try (var connection = db.getConnection(); var query = connection.prepareStatement("""
                SELECT input_hash,embedding::real[],actual_tokens FROM docindex.di_embedding_cache
                WHERE collection_id=? AND profile_hash=? AND purpose=? AND input_hash=ANY(?)
                """)) {
            bind(query, profile.id(), profile.profileHash(), purpose.name(),
                    connection.createArrayOf("text", hashes.toArray(String[]::new)));
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var vector = List.of((Float[]) rows.getArray(2).getArray());
                    PostgresCollections.vector(vector, profile.dimensions());
                    result.put(rows.getString(1), new Value(vector, rows.getObject(3, Integer.class)));
                }
            }
        }
        return result;
    }

    public void rememberQuery(CollectionProfile profile, String hash, Value value) throws SQLException {
        try (var connection = db.getConnection()) {
            PGvector.registerTypes(connection);
            store(connection, profile, Purpose.QUERY, Map.of(hash, value));
        }
    }

    static void store(Connection connection, CollectionProfile profile, Purpose purpose, Map<String, Value> entries)
            throws SQLException {
        if (entries.isEmpty()) return;
        try (var insert = connection.prepareStatement("""
                INSERT INTO docindex.di_embedding_cache
                    (collection_id,profile_hash,purpose,input_hash,embedding,dimensions,actual_tokens)
                VALUES (?,?,?,?,CAST(? AS public.vector),?,?) ON CONFLICT DO NOTHING
                """)) {
            for (var entry : new java.util.TreeMap<>(entries).entrySet()) {
                var value = entry.getValue();
                bind(insert, profile.id(), profile.profileHash(), purpose.name(), entry.getKey(),
                        PostgresCollections.vector(value.vector(), profile.dimensions()), profile.dimensions(),
                        value.actualTokens());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }
}
