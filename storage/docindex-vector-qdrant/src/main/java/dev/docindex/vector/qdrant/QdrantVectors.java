package dev.docindex.vector.qdrant;

import dev.docindex.vector.http.RemoteVectors;
import dev.docindex.http.json.JsonEndpoint;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class QdrantVectors extends RemoteVectors {
    private final String path;

    public QdrantVectors(JsonEndpoint endpoint, String collection, int dimensions)
            throws IOException, InterruptedException {
        super(endpoint, collection);
        path = "collections/" + name;
        try {
            var config = call("GET", "", null).path("config").path("params").path("vectors");
            require(config.path("size").asInt() == dimensions && "Cosine".equals(config.path("distance").asText()));
        } catch (JsonEndpoint.Status e) {
            if (e.code != 404) throw e;
            created = true;
            require(call("PUT", "", Map.of("vectors", Map.of("size", dimensions, "distance", "Cosine"))).asBoolean());
        }
    }

    private JsonNode call(String method, String suffix, Object payload) throws IOException, InterruptedException {
        var response = endpoint.call(method, path + suffix, payload, "api-key");
        require("ok".equals(response.path("status").asText()));
        return response.path("result");
    }

    @Override public void upsert(List<Point> points) throws IOException, InterruptedException {
        var result = call("PUT", "/points?wait=true", Map.of("points", points));
        require("completed".equals(result.path("status").asText()));
    }

    @Override public void delete(List<UUID> ids) throws IOException, InterruptedException {
        var result = call("POST", "/points/delete?wait=true", Map.of("points", ids));
        require("completed".equals(result.path("status").asText()));
    }

    @Override public List<Match> search(List<Float> query, int limit) throws IOException, InterruptedException {
        var result = call("POST", "/points/query", Map.of("query", query, "limit", limit));
        return matches(result.path("points"), "id", "score", score -> score);
    }

    @Override public void scan(Batch visitor) throws IOException, InterruptedException {
        var request = new java.util.HashMap<String,Object>();
        request.put("limit", 64);
        request.put("with_vector", true);
        request.put("with_payload", false);
        while (true) {
            var page = call("POST", "/points/scroll", request);
            visitor.accept(points(page.path("points"), false));
            require(page.has("next_page_offset"));
            if (page.get("next_page_offset").isNull()) return;
            var offset = UUID.fromString(page.path("next_page_offset").asText());
            require(!offset.equals(request.put("offset", offset)));
        }
    }

    @Override public java.util.Set<UUID> present(List<UUID> keys) throws IOException, InterruptedException {
        if (keys.isEmpty()) return java.util.Set.of();
        return ids(call("POST", "/points", Map.of("ids", keys, "with_vector", false, "with_payload", false)), "id");
    }

    @Override public void drop() throws IOException, InterruptedException { call("DELETE", "", null); }
}
