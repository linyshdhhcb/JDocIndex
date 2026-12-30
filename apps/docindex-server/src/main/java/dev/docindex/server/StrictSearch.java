package dev.docindex.server;

import com.fasterxml.jackson.databind.JsonNode;
import dev.docindex.app.JDocIndex;
import dev.docindex.app.jdbc.TaskSearch;

import java.io.IOException;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Wire metadata binds the receipt. It never grants access to a collection or a source. */
final class StrictSearch {
    private StrictSearch() {}
    private static final Set<String> FIELDS = Set.of("mode", "scan", "collection", "query", "sources", "profileHash",
            "authorizationVersion", "batchNo", "requestId", "batchCount", "limit", "window", "lexical", "vector");

    record Receipt(String mode, String scan, String profileHash, String authorizationVersion,
                   int batchNo, int verifiedCount, String manifestSha256, String requestId, int batchCount) {}
    record Response(Receipt receipt, List<TaskSearch.Result> results) {}

    record Request(String collection, String query, TaskSearch.Manifest manifest, int limit, int vector,
                   String scan, String authorizationVersion, int batchNo, String requestId, int batchCount) {
        Response search(JDocIndex.DocumentIndexer index) throws IOException, InterruptedException, SQLException {
            try (var encoding = new TaskSearch.QueryEncoding()) {
                return search(index, encoding);
            }
        }

        Response search(JDocIndex.DocumentIndexer index, TaskSearch.QueryEncoding encoding)
                throws IOException, InterruptedException, SQLException {
            String key = dev.docindex.task.TaskHashes.hash(requestId, authorizationVersion, collection, query,
                    manifest.profileHash(), scan, Integer.toString(vector), Integer.toString(batchCount));
            encoding.bind(key);
            var rows = index.strict(collection, query, manifest, limit, vector, encoding);
            encoding.bind(key);
            var receipt = new Receipt("strict-v1", scan, manifest.profileHash(), authorizationVersion,
                    batchNo, manifest.generations().size(), manifest.digest(), requestId, batchCount);
            return new Response(receipt, rows);
        }
    }

    static Response run(JDocIndex.DocumentIndexer index, JsonNode body)
            throws IOException, InterruptedException, SQLException {
        return parse(body).search(index);
    }

    static Request parse(JsonNode body) {
        if (body == null || !body.isObject() || body.size() != FIELDS.size()) throw invalid();
        for (String field : FIELDS) if (!body.hasNonNull(field)) throw invalid();
        String mode = body.path("mode").textValue();
        String scan = body.path("scan").textValue();
        if (!"strict-v1".equals(mode) || !("BATCH".equals(scan) || "GLOBAL".equals(scan))) throw invalid();
        String query = text(body, "query", 8192);
        String collection = text(body, "collection", 256);
        String authorization = text(body, "authorizationVersion", 64);
        if (!authorization.matches("[0-9a-f]{64}")) throw invalid();
        String requestId = text(body, "requestId", 36);
        if (!java.util.UUID.fromString(requestId).toString().equals(requestId)) throw invalid();
        int batchCount = number(body, "batchCount", "GLOBAL".equals(scan) ? 1 : 24);
        int batch = number(body, "batchNo", batchCount);
        int limit = number(body, "limit", 24);
        if (number(body, "window", 50) != 50 || weight(body, "lexical") != 1) throw invalid();
        int vector = weight(body, "vector");
        var sources = body.path("sources");
        int cap = "GLOBAL".equals(scan) ? 4096 : 100;
        if (!sources.isArray() || sources.isEmpty() || sources.size() > cap) throw invalid();
        var generations = new LinkedHashMap<String, Long>();
        String last = "";
        for (var source : sources) {
            var generation = source.path("generation");
            if (!source.isObject() || source.size() != 2 || !generation.isIntegralNumber()
                    || !generation.canConvertToLong() || generation.longValue() < 1) throw invalid();
            String key = text(source, "sourceKey", 256);
            if (key.compareTo(last) <= 0) throw invalid();
            generations.put(key, generation.longValue());
            last = key;
        }
        var manifest = new TaskSearch.Manifest(text(body, "profileHash", 64), generations);
        return new Request(collection, query, manifest, limit, vector, scan, authorization, batch, requestId, batchCount);
    }

    private static int weight(JsonNode body, String name) {
        var value = body.path(name);
        if (!value.isNumber() || !(value.doubleValue() == 0 || value.doubleValue() == 1)) throw invalid();
        return value.intValue();
    }

    private static String text(JsonNode body, String name, int max) {
        String value = body.path(name).textValue();
        if (value == null || value.isBlank() || value.length() > max) throw invalid();
        return value;
    }

    private static int number(JsonNode body, String name, int max) {
        var value = body.path(name);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1 || value.intValue() > max) {
            throw invalid();
        }
        return value.intValue();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid strict search");
    }
}
