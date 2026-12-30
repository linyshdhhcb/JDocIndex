package dev.docindex.server;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;

record RerankRequest(String collection, String query, String requestId, String profileHash,
                     String authorizationVersion, List<String> tickets, List<String> candidateIds) {
    static RerankRequest parse(JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 7) throw invalid();
        return new RerankRequest(text(body, "collection", 256), text(body, "query", 8192),
                uuid(text(body, "requestId", 36)), digest(text(body, "profileHash", 64)),
                digest(text(body, "authorizationVersion", 64)), list(body.path("tickets"), RerankRequest::uuid),
                list(body.path("candidateIds"), RerankRequest::digest));
    }

    private static String text(JsonNode body, String key, int max) {
        var value = body.path(key);
        if (!value.isTextual() || value.textValue().isBlank() || value.textValue().length() > max) throw invalid();
        return value.textValue();
    }

    private static List<String> list(JsonNode values, java.util.function.UnaryOperator<String> validate) {
        if (!values.isArray() || values.isEmpty() || values.size() > 24) throw invalid();
        var seen = new LinkedHashSet<String>();
        for (var value : values) {
            if (!value.isTextual() || !seen.add(validate.apply(value.textValue()))) throw invalid();
        }
        return List.copyOf(seen);
    }

    private static String uuid(String value) {
        if (!UUID.fromString(value).toString().equals(value)) throw invalid();
        return value;
    }

    private static String digest(String value) {
        if (!value.matches("[a-f0-9]{64}")) throw invalid();
        return value;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid rerank request");
    }
}
