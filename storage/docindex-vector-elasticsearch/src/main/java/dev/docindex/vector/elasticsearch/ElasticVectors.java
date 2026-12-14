package dev.docindex.vector.elasticsearch;

import dev.docindex.vector.http.RemoteVectors;
import dev.docindex.http.json.JsonEndpoint;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ElasticVectors extends RemoteVectors {
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    public ElasticVectors(JsonEndpoint endpoint, String collection, int dimensions)
            throws IOException, InterruptedException {
        super(endpoint, collection);
        try {
            var field = call("GET", "/_mapping", null).path(name).path("mappings").path("properties").path("vector");
            require(field.path("dims").asInt() == dimensions && "cosine".equals(field.path("similarity").asText()));
        } catch (JsonEndpoint.Status e) {
            if (e.code != 404) throw e;
            created = true;
            var field = Map.of("type", "dense_vector", "dims", dimensions, "index", true, "similarity", "cosine");
            var created = call("PUT", "", Map.of("mappings", Map.of("properties", Map.of("vector", field))));
            require(created.path("acknowledged").asBoolean());
        }
    }

    private JsonNode call(String method, String suffix, Object payload) throws IOException, InterruptedException {
        return endpoint.call(method, name + suffix, payload, "ApiKey");
    }

    @Override public void upsert(List<Point> points) throws IOException, InterruptedException {
        var body = new ByteArrayOutputStream();
        for (var point : points) {
            line(body, Map.of("index", Map.of("_id", point.id())));
            line(body, Map.of("vector", point.vector()));
        }
        bulk(body, "index", points.size());
    }

    @Override public void delete(List<UUID> ids) throws IOException, InterruptedException {
        var body = new ByteArrayOutputStream();
        for (var id : ids) line(body, Map.of("delete", Map.of("_id", id)));
        bulk(body, "delete", ids.size());
    }

    private static void line(ByteArrayOutputStream body, Object row) throws IOException {
        body.writeBytes(JSON.writeValueAsBytes(row));
        body.write('\n');
    }

    private void bulk(ByteArrayOutputStream body, String operation, int count) throws IOException, InterruptedException {
        var rows = call("POST", "/_bulk?refresh=wait_for", body.toByteArray()).path("items");
        require(rows.isArray() && rows.size() == count);
        for (var row : rows) {
            var item = row.path(operation);
            int status = item.path("status").asInt();
            require(!item.has("error") && ((status >= 200 && status < 300)
                    || (operation.equals("delete") && status == 404 && "not_found".equals(item.path("result").asText()))));
        }
    }

    @Override public List<Match> search(List<Float> query, int limit) throws IOException, InterruptedException {
        var knn = Map.of("field", "vector", "query_vector", query, "k", limit, "num_candidates", limit * 5);
        var response = call("POST", "/_search", Map.of("knn", knn, "size", limit, "_source", false));
        require(!response.path("timed_out").asBoolean(true) && response.path("_shards").path("failed").asInt(-1) == 0);
        return matches(response.path("hits").path("hits"), "_id", "_score", score -> 2 * score - 1);
    }

    @Override public void scan(Batch visitor) throws IOException, InterruptedException {
        var page = call("POST", "/_search?scroll=2m", Map.of("size", 64, "sort", List.of("_doc")));
        String cursor = null;
        try {
            while (true) {
                cursor = page.path("_scroll_id").asText();
                require(!cursor.isBlank() && !page.path("timed_out").asBoolean(true)
                        && page.path("_shards").path("failed").asInt(-1) == 0);
                var batch = points(page.path("hits").path("hits"), true);
                if (batch.isEmpty()) break;
                visitor.accept(batch);
                page = endpoint.call("POST", "_search/scroll", Map.of("scroll", "2m", "scroll_id", cursor), "ApiKey");
            }
        } finally {
            if (cursor != null && !cursor.isBlank())
                endpoint.call("DELETE", "_search/scroll", Map.of("scroll_id", List.of(cursor)), "ApiKey");
        }
    }

    @Override public java.util.Set<UUID> present(List<UUID> keys) throws IOException, InterruptedException {
        if (keys.isEmpty()) return java.util.Set.of();
        var rows = call("POST", "/_mget?_source=false", Map.of("ids", keys)).path("docs");
        require(rows.isArray() && rows.size() == keys.size());
        var found = new java.util.HashSet<UUID>();
        for (int i = 0; i < keys.size(); i++) {
            var row = rows.get(i);
            require(!row.has("error") && row.path("found").isBoolean()
                    && keys.get(i).toString().equals(row.path("_id").asText()));
            if (row.get("found").booleanValue()) found.add(keys.get(i));
        }
        return java.util.Set.copyOf(found);
    }

    @Override public void drop() throws IOException, InterruptedException { call("DELETE", "", null); }
}
