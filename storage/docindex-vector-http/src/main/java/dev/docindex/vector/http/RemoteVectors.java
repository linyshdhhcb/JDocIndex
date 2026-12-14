package dev.docindex.vector.http;

import dev.docindex.http.json.JsonEndpoint;
import com.fasterxml.jackson.databind.JsonNode;
import dev.docindex.rag.VectorStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.DoubleUnaryOperator;

public abstract class RemoteVectors implements VectorStore.Auditable {
    protected static List<Point> points(JsonNode rows, boolean elastic) throws IOException {
        require(rows.isArray());
        var result = new ArrayList<Point>();
        for (var row : rows) {
            var values = (elastic ? row.path("_source") : row).path("vector");
            require(values.isArray() && !values.isEmpty());
            var vector = new ArrayList<Float>(values.size());
            for (var value : values) {
                require(value.isNumber() && Float.isFinite(value.floatValue()));
                vector.add(value.floatValue());
            }
            result.add(new Point(UUID.fromString(row.path(elastic ? "_id" : "id").asText()), vector));
        }
        return List.copyOf(result);
    }

    protected boolean created;
    @Override public boolean createdOnOpen() { return created; }

    protected final JsonEndpoint endpoint;
    protected final String name;

    protected RemoteVectors(JsonEndpoint endpoint, String collection) {
        this.endpoint = endpoint;
        name = VectorStore.collectionName(collection);
    }

    protected static java.util.Set<UUID> ids(JsonNode rows, String field) throws IOException {
        require(rows.isArray());
        var found = new java.util.HashSet<UUID>();
        for (var row : rows) {
            require(row.path(field).isTextual());
            try { require(found.add(UUID.fromString(row.path(field).textValue()))); }
            catch (IllegalArgumentException invalid) { throw new IOException("invalid vector ID", invalid); }
        }
        return java.util.Set.copyOf(found);
    }

    protected static void require(boolean condition) throws IOException {
        if (!condition) throw new IOException("vector service returned an invalid or incomplete result");
    }

    protected static List<Match> matches(JsonNode rows, String id, String score, DoubleUnaryOperator toCosine)
            throws IOException {
        require(rows.isArray());
        var results = new ArrayList<Match>();
        for (var row : rows) {
            require(row.path(id).isTextual() && row.path(score).isNumber());
            try {
                results.add(new Match(UUID.fromString(row.get(id).textValue()),
                        toCosine.applyAsDouble(row.get(score).doubleValue())));
            } catch (IllegalArgumentException bad) {
                throw new IOException("invalid vector service match");
            }
        }
        return List.copyOf(results);
    }

    public abstract void drop() throws IOException, InterruptedException;
}
