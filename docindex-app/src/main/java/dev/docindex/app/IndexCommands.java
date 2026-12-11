package dev.docindex.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient.Profile;
import dev.docindex.store.postgres.PostgresCollections;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

final class IndexCommands {
    private static final ObjectMapper JSON = new ObjectMapper();

    private IndexCommands() {
    }

    static String createCollection(String name) throws IOException, InterruptedException, SQLException {
        var collections = new PostgresCollections(IndexDatabase.openDataSource());
        try (var transport = transport()) {
            String model = System.getenv().getOrDefault("DOCINDEX_OLLAMA_MODEL", "embeddinggemma:300m");
            var profile = client(transport).probe(model);
            return JSON.writeValueAsString(collections.create(namespace(), name, profile.modelId(),
                    profile.digest(), profile.dimensions()));
        }
    }

    static String search(String collection, String query, int limit)
            throws IOException, InterruptedException, SQLException {
        if (query.isBlank() || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Search requires a nonblank query and a limit between 1 and 100");
        }
        var collections = new PostgresCollections(IndexDatabase.openDataSource());
        var profile = collections.require(namespace(), collection);
        List<Float> vector;
        try (var transport = transport()) {
            vector = client(transport).embed(new Profile(profile.modelId(), profile.modelDigest(),
                    profile.dimensions()), List.of(query)).getFirst();
        }
        var hits = new ArrayList<Hit>();
        for (var hit : collections.search(profile, vector, limit)) {
            hits.add(new Hit(hit.chunkId(), hit.sourceKey(), hit.generation(), hit.ordinal(), hit.content(),
                    JSON.readTree(hit.provenanceJson()), hit.cosineDistance()));
        }
        return JSON.writeValueAsString(hits);
    }

    private static String namespace() {
        return System.getenv().getOrDefault("DOCINDEX_NAMESPACE", "local");
    }

    private static HttpClient transport() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static OllamaEmbeddingClient client(HttpClient transport) {
        String endpoint = System.getenv().getOrDefault("DOCINDEX_OLLAMA_URL", "http://127.0.0.1:11434");
        return new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(30),
                4 * 1024 * 1024, 16, 1);
    }

    private record Hit(String chunkId, String sourceKey, long generation, int ordinal, String content,
                       JsonNode provenance, double cosineDistance) {
    }
}
