package dev.docindex.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient.Profile;
import dev.docindex.job.dbscheduler.DbSchedulerWorker;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresIngestRequests;
import dev.docindex.store.postgres.PostgresIndexWork;
import dev.docindex.store.postgres.PostgresOutbox.Outcome;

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
    static final String PIPELINE_VERSION = "xberg-1.5.4-markdown-ir-source-pages-slides-order-sheets-table-rows-formula-cache-diagnostics-v7-heading-2048-table-groups-v2";

    private IndexCommands() {
    }

    static boolean doctor() throws IOException, InterruptedException {
        var database = databaseHealth();
        var model = modelHealth();
        Path root = dataRoot();
        Path existing = root;
        while (!Files.exists(existing) && existing.getParent() != null) {
            existing = existing.getParent();
        }
        boolean writable = directoryWritable(existing);
        var javaVersion = Runtime.version();
        boolean ready = javaVersion.feature() == 25 && writable && database.ready() && model.profile() != null;
        var results = new DoctorReport(ready, javaVersion.toString(), root.toString(), writable, database, model);
        System.out.println(JSON.writeValueAsString(results));
        return ready;
    }

    private static boolean directoryWritable(Path directory) {
        if (!Files.isDirectory(directory)) {
            return false;
        }
        try {
            Path probe = Files.createTempFile(directory, ".docindex-write-", ".tmp");
            Files.delete(probe);
            return true;
        } catch (IOException | SecurityException failure) {
            return false;
        }
    }

    private static IndexDatabase.Health databaseHealth() {
        try {
            return IndexDatabase.inspect();
        } catch (IllegalArgumentException failure) {
            String error = System.getenv("DOCINDEX_JDBC_PASSWORD") == null
                    ? "DOCINDEX_JDBC_PASSWORD is required" : "Invalid JDBC configuration";
            return new IndexDatabase.Health(false, null, null, false, error);
        } catch (SQLException failure) {
            return new IndexDatabase.Health(false, null, null, false, "SQLSTATE " + failure.getSQLState());
        }
    }

    private static ModelHealth modelHealth() throws InterruptedException {
        String model = configuredModel();
        try (var transport = transport()) {
            return new ModelHealth(model, client(transport).probe(model), null);
        } catch (IllegalArgumentException failure) {
            return new ModelHealth(model, null, "Invalid Ollama configuration");
        } catch (IOException failure) {
            String detail = failure.getMessage();
            return new ModelHealth(model, null, detail == null ? failure.getClass().getSimpleName() : detail);
        }
    }

    static String createCollection(String name) throws IOException, InterruptedException, SQLException {
        var collections = new PostgresCollections(IndexDatabase.openDataSource());
        try (var transport = transport()) {
            var profile = client(transport).probe(configuredModel());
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
        var ocr = OcrProfile.fromEnvironment();
        var dataSource = IndexDatabase.openDataSource();
        var profile = new PostgresCollections(dataSource).require(namespace(), collection);
        Path root = dataRoot().resolve("snapshots");
        var snapshot = new LocalInputSnapshotStore(root, DocIndexMain.MAX_INPUT_BYTES).capture(input);
        var submission = new PostgresIngestRequests(dataSource).accept(profile, sourceKey, idempotencyKey,
                root, snapshot, ocr.pipelineVersion());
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

    static String approve(String id, String hash, String actor) throws IOException, SQLException {
        var work = new PostgresIndexWork(IndexDatabase.openDataSource());
        return JSON.writeValueAsString(work.approve(namespace(), UUID.fromString(id), hash, actor));
    }

    static void worker() throws IOException, InterruptedException {
        var dataSource = IndexDatabase.openDataSource();
        dataSource.setSocketTimeout(30);
        var work = new PostgresIndexWork(dataSource);
        Path root = dataRoot();
        var ocr = OcrProfile.fromEnvironment();
        var processor = DocIndexMain.processor(root.resolve("snapshots"), root.resolve("attempts"), ocr);
        try (var transport = transport();
             var runtime = DbSchedulerWorker.start(dataSource,
                     new IndexJobProcessor(work, processor, client(transport), root, ocr.pipelineVersion())::execute)) {
            var shutdown = new Thread(runtime::close, "docindex-worker-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);
            try {
                System.err.println("JDocIndex worker started");
                while (!Thread.currentThread().isInterrupted()) {
                    Outcome outcome;
                    try {
                        outcome = runtime.dispatch(namespace());
                    } catch (SQLException failure) {
                        System.err.println("Outbox polling failed (SQLSTATE " + failure.getSQLState() + ")");
                        Thread.sleep(Duration.ofSeconds(2));
                        continue;
                    }
                    if (outcome == Outcome.IDLE) {
                        Thread.sleep(Duration.ofMillis(250));
                    }
                }
            } finally {
                Runtime.getRuntime().removeShutdownHook(shutdown);
            }
        }
    }

    private static Path dataRoot() {
        return Path.of(System.getenv().getOrDefault("DOCINDEX_DATA_DIR", ".local/docindex"))
                .toAbsolutePath().normalize();
    }

    private static String namespace() {
        return System.getenv().getOrDefault("DOCINDEX_NAMESPACE", "local");
    }

    private static String configuredModel() {
        return System.getenv().getOrDefault("DOCINDEX_OLLAMA_MODEL", "embeddinggemma:300m");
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

    private record DoctorReport(boolean ready, String java, String dataDirectory, boolean directoryWritable,
                                IndexDatabase.Health postgres, ModelHealth ollama) {
    }

    private record ModelHealth(String modelId, Profile profile, String error) {
    }
}
