package dev.docindex.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import dev.docindex.core.parser.ParserProcessRunner;
import dev.docindex.core.parser.ParserWorkerException;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.app.JobEmbeddings.Profile;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.adapters.JsonEndpoint;
import dev.docindex.rag.adapters.OpenAiModels;
import dev.docindex.job.dbscheduler.DbSchedulerWorker;
import dev.docindex.store.postgres.PostgresEmbeddingCache;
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
        var parser = parserHealth();
        boolean ready = javaVersion.feature() == 25 && writable && database.ready() && model.profile() != null
                && parser.ready();
        var results = new DoctorReport(ready, javaVersion.toString(), root.toString(), writable, database, model, parser,
                System.getenv().getOrDefault("DOCINDEX_EMBEDDING_PROVIDER", "ollama"));
        System.out.println(JSON.writeValueAsString(results));
        return ready;
    }

    static ParserHealth parserHealth() throws InterruptedException {
        IndexPipeline pipeline;
        String profile;
        try {
            pipeline = IndexPipeline.fromEnvironment();
            profile = pipeline.parserProfile();
        } catch (IOException | IllegalArgumentException failure) {
            return new ParserHealth(false, null, List.of(), "DISABLED", failure.getMessage());
        }
        String error;
        try {
            var result = new ParserProcessRunner().run(DocIndexMain.workerCommand(pipeline, true),
                    Path.of("").toAbsolutePath(), Duration.ofSeconds(45), 4096);
            error = result.exitCode() == 0 ? null : ParserWorkerException.description(result.exitCode());
        } catch (IOException failure) {
            error = failure.getMessage() != null && failure.getMessage().startsWith("NATIVE_LOAD_FAILED:")
                    ? failure.getMessage() : "PARSER_PROBE_FAILED: check the child JVM and Xberg runtime";
        }
        return new ParserHealth(error == null, profile, pipeline.ocr().languages(), "DISABLED", error);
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
            return new ModelHealth(model, null, "Invalid embedding configuration");
        } catch (IOException failure) {
            String detail = failure.getMessage();
            return new ModelHealth(model, null, detail == null ? failure.getClass().getSimpleName() : detail);
        }
    }

    static String createCollection(String name) throws IOException, InterruptedException, SQLException {
        var collections = new PostgresCollections(IndexDatabase.openDataSource());
        try (var transport = transport()) {
            var client = client(transport);
            var profile = client.probe(configuredModel());
            return JSON.writeValueAsString(collections.create(namespace(), name, profile.modelId(),
                    profile.digest(), profile.dimensions(), client.contextLength(profile), client.provider()));
        }
    }

    static String search(String collection, String query, int limit)
            throws IOException, InterruptedException, SQLException {
        try (var transport = transport()) {
            return JSON.writeValueAsString(hits(search(IndexDatabase.openDataSource(), namespace(), collection,
                    query, limit, client(transport))));
        }
    }

    static List<Hit> hits(List<PostgresCollections.SearchHit> results) throws IOException {
        var hits = new ArrayList<Hit>();
        for (var hit : results) {
            hits.add(new Hit(hit.chunkId(), hit.sourceKey(), hit.generation(), hit.ordinal(), hit.content(),
                    JSON.readTree(hit.provenanceJson()), hit.cosineDistance()));
        }
        return List.copyOf(hits);
    }

    static List<PostgresCollections.SearchHit> search(javax.sql.DataSource db, String namespace, String collection,
                                                      String query, int limit, JobEmbeddings client)
            throws IOException, InterruptedException, SQLException {
        if (query.isBlank() || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Search requires a nonblank query and a limit between 1 and 100");
        }
        var collections = new PostgresCollections(db);
        var profile = collections.require(namespace, collection);
        var cache = new PostgresEmbeddingCache(db);
        String input = dev.docindex.api.EmbeddingText.query(query);
        String hash;
        try {
            hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        var cached = cache.lookup(profile, PostgresEmbeddingCache.Purpose.QUERY, List.of(hash)).get(hash);
        List<Float> vector;
        var model = client.bind(profile);
        if (cached == null) {
            var response = client.embedMeasured(model, List.of(input));
            vector = response.vectors().getFirst();
            cache.rememberQuery(profile, hash, new PostgresEmbeddingCache.Value(vector, response.actualTokens()));
        } else {
            client.verifyProfile(model);
            vector = cached.vector();
        }
        return collections.search(profile, vector, limit);
    }

    static String ingest(Path input, String collection, String sourceKey, String idempotencyKey, int waitSeconds)
            throws IOException, SQLException, InterruptedException {
        var pipeline = IndexPipeline.fromEnvironment();
        var dataSource = IndexDatabase.openDataSource();
        var profile = new PostgresCollections(dataSource).require(namespace(), collection);
        Path root = dataRoot().resolve("snapshots");
        var snapshot = new LocalInputSnapshotStore(root, DocIndexMain.MAX_INPUT_BYTES).capture(input);
        var submission = new PostgresIngestRequests(dataSource).accept(profile, sourceKey, idempotencyKey,
                root, snapshot, pipeline.version());
        if (!submission.retainedInputSnapshot()) {
            try {
                Files.deleteIfExists(snapshot.path());
                Files.deleteIfExists(snapshot.path().getParent());
            } catch (IOException failure) {
                System.err.println("Could not remove the unused input snapshot");
            }
        }
        var id = submission.result().jobId();
        if (waitSeconds > 0 && id != null) {
            var requests = new PostgresIngestRequests(dataSource);
            long deadline = System.nanoTime() + Duration.ofSeconds(waitSeconds).toNanos();
            while (true) {
                var job = requests.requireJob(namespace(), id);
                boolean pending = job.status().equals("ACCEPTED") || job.status().equals("RUNNING");
                if (!pending || System.nanoTime() >= deadline) {
                    return JSON.writeValueAsString(java.util.Map.of("submission", submission.result(),
                            "job", job, "timedOut", pending));
                }
                Thread.sleep(200);
            }
        }
        return JSON.writeValueAsString(submission.result());
    }

    static String scan(Path root, String name, boolean prune) throws IOException, SQLException {
        var db = IndexDatabase.openDataSource();
        var collection = new PostgresCollections(db).require(namespace(), name);
        return JSON.writeValueAsString(DirectoryScan.run(db, collection, root, dataRoot().resolve("snapshots"),
                DocIndexMain.MAX_INPUT_BYTES, IndexPipeline.fromEnvironment().version(), prune));
    }

    static String backup(Path archive, boolean restore) throws IOException, SQLException, InterruptedException {
        var db = IndexDatabase.openDataSource();
        Path bin = Path.of(System.getenv().getOrDefault("DOCINDEX_PG_BIN", ""));
        return JSON.writeValueAsString(restore ? IndexBackup.restore(db, dataRoot(), archive, bin)
                : IndexBackup.backup(db, dataRoot(), archive, bin));
    }

    static String gc(String name, int days, boolean apply) throws IOException, SQLException {
        var db = IndexDatabase.openDataSource();
        var collection = new PostgresCollections(db).require(namespace(), name);
        return JSON.writeValueAsString(GenerationGc.run(db, dataRoot(), collection.id(), days, apply));
    }

    static String delete(String source, String collection, String key) throws IOException, SQLException {
        var db = IndexDatabase.openDataSource();
        var profile = new PostgresCollections(db).require(namespace(), collection);
        return JSON.writeValueAsString(new PostgresIngestRequests(db).delete(profile, source, key));
    }

    static String cancel(String id) throws IOException, SQLException {
        var work = new PostgresIndexWork(IndexDatabase.openDataSource());
        String status = work.cancel(namespace(), UUID.fromString(id));
        return JSON.writeValueAsString(java.util.Map.of("id", id, "status", status));
    }

    static String retry(String id, String key) throws IOException, SQLException {
        var work = new PostgresIndexWork(IndexDatabase.openDataSource());
        return JSON.writeValueAsString(work.retry(namespace(), UUID.fromString(id), key,
                System.getProperty("user.name", "local")));
    }

    static String job(String id) throws IOException, SQLException {
        UUID jobId = UUID.fromString(id);
        var requests = new PostgresIngestRequests(IndexDatabase.openDataSource());
        return JSON.writeValueAsString(requests.requireJob(namespace(), jobId));
    }

    static String review(String[] args) throws IOException, SQLException {
        UUID id = UUID.fromString(args[2]);
        var work = new PostgresIndexWork(IndexDatabase.openDataSource());
        if (args.length == 3 && args[1].equals("get")) {
            return JSON.writeValueAsString(work.review(namespace(), id));
        }
        var decision = switch (args[1]) {
            case "approve" -> PostgresIndexWork.Decision.APPROVE;
            case "reject" -> PostgresIndexWork.Decision.REJECT;
            default -> throw new IllegalArgumentException("Expected review approve, reject or get");
        };
        var options = new java.util.HashMap<String, String>();
        for (int i = 3; i < args.length; i += 2) {
            if (i + 1 >= args.length || !List.of("--actor", "--reason", "--idempotency-key", "--report-hash").contains(args[i])
                    || options.putIfAbsent(args[i], args[i + 1]) != null) {
                throw new IllegalArgumentException("Invalid or repeated review option");
            }
        }
        return JSON.writeValueAsString(work.decide(namespace(), id, options.get("--report-hash"),
                options.getOrDefault("--actor", System.getProperty("user.name", "local")),
                options.getOrDefault("--idempotency-key", "job:" + id), decision, options.get("--reason")));
    }

    static void serve(String[] args) throws IOException, InterruptedException {
        boolean startWorker = args[args.length - 1].equals("--worker");
        int end = args.length - (startWorker ? 1 : 0);
        if (end != 1 && !(end == 3 && args[1].equals("--port"))) throw new IllegalArgumentException("Invalid serve flags");
        int port = end == 1 ? 8080 : Integer.parseInt(args[2]);
        var pipeline = IndexPipeline.fromEnvironment();
        var options = new JDocIndex.Options(pipeline.maxChunkCodePoints(), pipeline.policy(), pipeline.ocr().tessdata(),
                String.join("+", pipeline.ocr().languages()), pipeline.excelProvider() != null);
        var config = new JDocIndex.Config(namespace(), dataRoot(),
                URI.create(System.getenv().getOrDefault("DOCINDEX_OLLAMA_URL", "http://127.0.0.1:11434")),
                configuredModel(), options);
        var db = IndexDatabase.openDataSource();
        db.setSocketTimeout(30);
        try (var transport = transport(); var index = JDocIndex.openBound(config, db, client(transport));
             var worker = JDocIndex.workerBound(config, db, index.binding());
             var api = new IndexHttpServer(index, port, System.getenv("DOCINDEX_HTTP_TOKEN"),
                     System.getenv("DOCINDEX_HTTP_BIND"))) {
            if (startWorker) worker.start();
            api.start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                api.close();
                worker.close();
            }, "docindex-http-stop"));
            System.err.println("JDocIndex HTTP listening on " + api.host() + ":" + api.port() + ", worker=" + startWorker);
            new java.util.concurrent.CountDownLatch(1).await();
        }
    }

    static void worker() throws IOException, InterruptedException {
        var dataSource = IndexDatabase.openDataSource();
        dataSource.setSocketTimeout(30);
        var work = new PostgresIndexWork(dataSource);
        Path root = dataRoot();
        var pipeline = IndexPipeline.fromEnvironment();
        var processor = DocIndexMain.processor(root.resolve("snapshots"), root.resolve("attempts"), pipeline);
        try (var transport = transport();
             var runtime = DbSchedulerWorker.start(dataSource,
                     new IndexJobProcessor(work, processor, client(transport), root, pipeline.version())::execute)) {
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
        return configuredModel(System.getenv());
    }

    private static String configuredModel(java.util.Map<String, String> env) {
        return switch (env.getOrDefault("DOCINDEX_EMBEDDING_PROVIDER", "ollama")) {
            case "local" -> "char-bigram-v1";
            case "openai" -> env.getOrDefault("DOCINDEX_EMBEDDING_MODEL", "");
            default -> env.getOrDefault("DOCINDEX_OLLAMA_MODEL", "embeddinggemma:300m");
        };
    }

    private static HttpClient transport() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static JobEmbeddings client(HttpClient transport) {
        return binding(transport, System.getenv());
    }

    static JobEmbeddings binding(HttpClient transport, java.util.Map<String, String> env) {
        String provider = env.getOrDefault("DOCINDEX_EMBEDDING_PROVIDER", "ollama");
        String model = configuredModel(env);
        return switch (provider) {
            case "ollama" -> JobEmbeddings.nativeClient(new OllamaEmbeddingClient(
                    URI.create(env.getOrDefault("DOCINDEX_OLLAMA_URL", "http://127.0.0.1:11434")),
                    transport, Duration.ofSeconds(30), 4 * 1024 * 1024, 16, 1));
            case "local" -> JobEmbeddings.fixed(provider, model, EmbeddingModel.characterNgrams(512));
            case "openai" -> {
                var endpoint = new JsonEndpoint(URI.create(env.getOrDefault("DOCINDEX_EMBEDDING_URL", "")),
                        transport, env.get("DOCINDEX_EMBEDDING_KEY"), Duration.ofSeconds(30), 2,
                        Integer.parseInt(env.getOrDefault("DOCINDEX_EMBEDDING_RPS", "0")));
                yield JobEmbeddings.fixed(provider, model, OpenAiModels.open(endpoint, model,
                        env.getOrDefault("DOCINDEX_EMBEDDING_REVISION", ""),
                        Integer.parseInt(env.getOrDefault("DOCINDEX_EMBEDDING_DIMENSIONS", "0")), 16));
            }
            default -> throw new IllegalArgumentException("Unknown embedding provider");
        };
    }

    record Hit(String chunkId, String sourceKey, long generation, int ordinal, String content,
                       JsonNode provenance, double cosineDistance) {
    }

    private record DoctorReport(boolean ready, String java, String dataDirectory, boolean directoryWritable,
                                IndexDatabase.Health postgres, ModelHealth ollama, ParserHealth parser, String embeddingProvider) {
    }

    record ParserHealth(boolean ready, String profile, List<String> ocrLanguages, String minerU, String error) {
    }

    private record ModelHealth(String modelId, Profile profile, String error) {
    }
}
