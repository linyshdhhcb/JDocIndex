package dev.docindex.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient.Profile;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresIngestRequests;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class IndexCommands {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PIPELINE_VERSION = "xberg-1.5.5-markdown-ir-v1-heading-2048-v1";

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

    static String ingest(Path input, String collection, String sourceKey, String idempotencyKey)
            throws IOException, SQLException {
        var dataSource = IndexDatabase.openDataSource();
        var profile = new PostgresCollections(dataSource).require(namespace(), collection);
        Path root = Path.of(System.getenv().getOrDefault("DOCINDEX_DATA_DIR", ".local/docindex"))
                .toAbsolutePath().normalize().resolve("snapshots");
        var snapshot = new LocalInputSnapshotStore(root, 50L * 1024 * 1024).capture(input);
        var submission = new PostgresIngestRequests(dataSource).accept(profile, sourceKey, idempotencyKey,
                root, snapshot, PIPELINE_VERSION);
        if (!submission.retainedInputSnapshot()) {
            try {
                Files.deleteIfExists(snapshot.path());
                Files.deleteIfExists(snapshot.path().getParent());
            } catch (IOException failure) {
                System.err.println("Could not remove the unused input snapshot");
            }
        }
        return JSON.writeValueAsString(submission.result());
    }

    static String job(String id) throws IOException, SQLException {
        UUID jobId = UUID.fromString(id);
        var requests = new PostgresIngestRequests(IndexDatabase.openDataSource());
        return JSON.writeValueAsString(requests.requireJob(namespace(), jobId));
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
