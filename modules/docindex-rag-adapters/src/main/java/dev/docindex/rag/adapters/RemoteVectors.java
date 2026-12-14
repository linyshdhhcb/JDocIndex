package dev.docindex.rag.adapters;

import com.fasterxml.jackson.databind.JsonNode;
import dev.docindex.rag.VectorStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.DoubleUnaryOperator;

abstract class RemoteVectors implements VectorStore {
    boolean created;
    @Override public boolean createdOnOpen() { return created; }

    final JsonEndpoint endpoint;
    final String name;

    RemoteVectors(JsonEndpoint endpoint, String collection) {
        this.endpoint = endpoint;
        name = VectorStore.collectionName(collection);
    }

    static void require(boolean condition) throws IOException {
        if (!condition) throw new IOException("vector service returned an invalid or incomplete result");
    }

    static List<Match> matches(JsonNode rows, String id, String score, DoubleUnaryOperator toCosine)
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

    abstract void drop() throws IOException, InterruptedException;
}
