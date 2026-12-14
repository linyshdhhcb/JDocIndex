package dev.docindex.vector.milvus;

import dev.docindex.vector.http.RemoteVectors;
import dev.docindex.http.json.JsonEndpoint;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

public final class MilvusVectors extends RemoteVectors {
    public MilvusVectors(JsonEndpoint endpoint, String collection, int dimensions)
            throws IOException, InterruptedException {
        super(endpoint, collection);
        var exists = call("collections/has", Map.of()).path("has");
        require(exists.isBoolean());
        if (!exists.booleanValue()) {
            created = true;
            call("collections/create", Map.of("dimension", dimensions, "metricType", "COSINE",
                    "idType", "VarChar", "primaryFieldName", "id", "vectorFieldName", "vector",
                    "autoID", false, "params", Map.of("max_length", 36, "consistencyLevel", "Strong")));
        }
        call("collections/load", Map.of());
        for (int attempt = 0; attempt < 60; attempt++) {
            var state = call("collections/get_load_state", Map.of()).path("loadState").asText();
            if ("LoadStateLoaded".equals(state) || "Loaded".equals(state)) return;
            Thread.sleep(500);
        }
        throw new IOException("Milvus collection load timed out");
    }

    private JsonNode call(String op, Map<String, ?> parameters) throws IOException, InterruptedException {
        var body = new HashMap<String, Object>(parameters);
        body.put("collectionName", name);
        var response = endpoint.call("POST", "v2/vectordb/" + op, body, "Bearer");
        var code = response.path("code");
        if (!code.isIntegralNumber() || code.longValue() != 0) {
            throw new IOException("Milvus operation failed, code " + code.asLong(-1));
        }
        return response.path("data");
    }

    @Override public void upsert(List<Point> points) throws IOException, InterruptedException {
        var result = call("entities/upsert", Map.of("data", points));
        require(result.path("upsertCount").asLong(-1) == points.size());
    }

    @Override public void delete(List<UUID> ids) throws IOException, InterruptedException {
        var filter = ids.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(",", "id in [", "]"));
        call("entities/delete", Map.of("filter", filter));
    }

    @Override public List<Match> search(List<Float> query, int limit) throws IOException, InterruptedException {
        var rows = call("entities/search", Map.of("data", List.of(query), "annsField", "vector", "limit", limit,
                "outputFields", List.of("id"), "consistencyLevel", "Strong"));
        return matches(rows, "id", "distance", score -> score);
    }

    @Override public void scan(Batch visitor) throws IOException, InterruptedException {
        scanPrefix("", visitor);
    }

    private void scanPrefix(String prefix, Batch visitor) throws IOException, InterruptedException {
        var rows = call("entities/query", Map.of("filter", "id like \"" + prefix + "%\"",
                "outputFields", List.of("id", "vector"), "limit", 65, "consistencyLevel", "Strong"));
        require(rows.isArray());
        if (rows.size() <= 64) {
            visitor.accept(points(rows, false));
            return;
        }
        require(prefix.length() < 36);
        if (List.of(8, 13, 18, 23).contains(prefix.length())) prefix += "-";
        for (char digit : "0123456789abcdef".toCharArray()) scanPrefix(prefix + digit, visitor);
    }

    @Override public java.util.Set<UUID> present(List<UUID> keys) throws IOException, InterruptedException {
        if (keys.isEmpty()) return java.util.Set.of();
        return ids(call("entities/get", Map.of("id", keys, "outputFields", List.of("id"),
                "consistencyLevel", "Strong")), "id");
    }

    @Override public void drop() throws IOException, InterruptedException { call("collections/drop", Map.of()); }
}
