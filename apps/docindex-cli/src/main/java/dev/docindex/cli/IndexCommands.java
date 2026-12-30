package dev.docindex.cli;

import dev.docindex.app.*;
import dev.docindex.server.IndexHttpServer;
import dev.docindex.worker.WorkerProcess;

import dev.docindex.app.jdbc.*;


import dev.docindex.task.TaskStore.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.core.parser.ParserProcessRunner;
import dev.docindex.core.parser.ParserWorkerException;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.app.jdbc.JobEmbeddings.Profile;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.embedding.openai.OpenAiModels;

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

public final class IndexCommands {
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

    public static ParserHealth parserHealth() throws InterruptedException {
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
                    Path.of("").toAbsolutePath(), Duration.ofSeconds(pipeline.external() == null ? 45 : 120), 4096);
            error = result.exitCode() == 0 ? null : ParserWorkerException.description(result.exitCode());
        } catch (IOException failure) {
            error = failure.getMessage() != null && failure.getMessage().startsWith("NATIVE_LOAD_FAILED:")
                    ? failure.getMessage() : "PARSER_PROBE_FAILED: check the configured parser runtime";
        }
        boolean miner = pipeline.external() != null && pipeline.external().backend().startsWith("mineru");
        return new ParserHealth(error == null, profile, pipeline.ocr().languages(),
                miner ? (error == null ? "ENABLED" : "UNAVAILABLE") : "DISABLED", error);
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

    static String admin(String[] args) throws IOException, SQLException {
        boolean quota = args[0].equals("quota");
        String name = args[quota ? 1 : 2];
        try (var http = transport(); var index = index(http)) {
            var keys = index.jobKeys(name);
            if (quota && args.length == 4) {
                keys.configureQuota(namespace(), name, Integer.parseInt(args[2]), Integer.parseInt(args[3]));
                return "quota updated";
            }
            if (quota) throw new IllegalArgumentException("invalid quota arguments");
            if (args[1].equals("issue") && args.length == 5) {
                int ttl = Integer.parseInt(args[3]);
                if (ttl < 1 || ttl > 31536000) throw new IllegalArgumentException("TTL out of range");
                var path = Path.of(args[4]);
                var policy = new dev.docindex.rag.jdbc.JdbcRagKeys.Policy(java.util.Set.of(
                        dev.docindex.rag.jdbc.JdbcRagIndex.Action.JOB_QUERY,
                        dev.docindex.rag.jdbc.JdbcRagIndex.Action.JOB_SEARCH), java.util.Map.of());
                var issued = keys.issue(namespace(), name, policy, java.time.Instant.now().plusSeconds(ttl));
                try {
                    var attributes = new ArrayList<java.nio.file.attribute.FileAttribute<?>>();
                    if (path.getFileSystem().supportedFileAttributeViews().contains("posix"))
                        attributes.add(java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
                    try (var channel = Files.newByteChannel(path, java.util.Set.of(
                            java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE),
                            attributes.toArray(java.nio.file.attribute.FileAttribute<?>[]::new))) {
                        var bytes = java.nio.charset.StandardCharsets.US_ASCII.encode(issued.token());
                        while (bytes.hasRemaining()) channel.write(bytes);
                    }
                } catch (IOException | RuntimeException failure) {
                    keys.revoke(issued.id());
                    throw failure;
                }
                return issued.id().toString();
            }
            if (args[1].equals("revoke") && args.length == 4)
                return Boolean.toString(keys.revoke(namespace(), name, UUID.fromString(args[3])));
            if (args[1].equals("audit") && args.length == 3)
                return JSON.writeValueAsString(keys.audit(namespace(), name));
            throw new IllegalArgumentException("invalid grant arguments");
        }
    }

    static String createCollection(String name, boolean explicitProbe)
            throws IOException, InterruptedException, SQLException {
        if (name.isBlank() || name.length() > 256) throw new IllegalArgumentException("invalid collection name");
        if (explicitProbe && !IndexDatabase.h2()) throw new IllegalArgumentException("probe requires H2");
        try (var http = transport();
             var index = JDocIndex.openBound(config(), IndexDatabase.tasks(), explicitProbe
                     ? CloudEmbeddings.open(http, System.getenv(), true) : client(http))) {
            return JSON.writeValueAsString(index.createCollection(name));
        }
    }

    static String checkCollection(String name) throws IOException, SQLException {
        if (!IndexDatabase.h2()) throw new IllegalArgumentException("offline check requires H2");
        try (var http = transport()) {
            var catalog = new JdbcCatalog(IndexDatabase.tasks(), config(), client(http));
            return JSON.writeValueAsString(catalog.reopen(name));
        }
    }

    static String advanced(Path path) throws IOException, SQLException, InterruptedException {
        try (var input = Files.newInputStream(path); var transport = transport(); var index = index(transport)) {
            var bytes = input.readNBytes(65537);
            if (bytes.length > 65536) throw new IllegalArgumentException("plan exceeds 64 KiB");
            var tree = JSON.copy().enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(bytes);
            return JSON.writeValueAsString(IndexHttpServer.advanced(index, tree));
        }
    }

    static String search(String collection, String query, int limit)
            throws IOException, InterruptedException, SQLException {
        try (var transport = transport(); var index = index(transport)) {
            return JSON.writeValueAsString(IndexHttpServer.hits(index.search(collection, query, limit)));
        }
    }

    static String ingest(Path input, String collection, String sourceKey, String idempotencyKey, int waitSeconds)
            throws IOException, SQLException, InterruptedException {
        try (var transport = transport(); var index = index(transport)) {
            var submission = index.submit(collection, sourceKey, idempotencyKey, input);
            if (waitSeconds > 0 && submission.jobId() != null) {
                long deadline = System.nanoTime() + Duration.ofSeconds(waitSeconds).toNanos();
                while (true) {
                    var job = index.getJob(submission.jobId());
                    boolean pending = job.status().equals("ACCEPTED") || job.status().equals("RUNNING");
                    if (!pending || System.nanoTime() >= deadline) {
                        return JSON.writeValueAsString(java.util.Map.of("submission", submission,
                                "job", job, "timedOut", pending));
                    }
                    Thread.sleep(200);
                }
            }
            return JSON.writeValueAsString(submission);
        }
    }

    static String scan(Path root, String name, boolean prune) throws IOException, SQLException {
        try (var http = transport(); var index = index(http)) {
            return JSON.writeValueAsString(index.scan(root, name, prune));
        }
    }

    static int importH2(String name) throws IOException, SQLException {
        if (IndexDatabase.h2()) throw new IllegalArgumentException("PostgreSQL destination required");
        var source = IndexDatabase.h2Source(required("DOCINDEX_SOURCE_JDBC_URL"),
                required("DOCINDEX_SOURCE_JDBC_USER"), required("DOCINDEX_SOURCE_JDBC_PASSWORD"));
        return JDocIndex.syncH2(source, Path.of(required("DOCINDEX_SOURCE_DATA_DIR")),
                IndexDatabase.tasks(), config(), name);
    }

    static int importPostgres(String name) throws IOException, SQLException {
        if (!IndexDatabase.h2()) throw new IllegalArgumentException("H2 destination required");
        var source = DatabaseExtension.installed().source(required("DOCINDEX_SOURCE_JDBC_URL"),
                required("DOCINDEX_SOURCE_JDBC_USER"), required("DOCINDEX_SOURCE_JDBC_PASSWORD"));
        try (var transport = transport()) {
            return DatabaseExtension.installed().importData(source, Path.of(required("DOCINDEX_SOURCE_DATA_DIR")),
                    IndexDatabase.tasks(), config(), client(transport), name);
        }
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException(key + " required");
        return value;
    }

    static String backup(Path archive, boolean restore) throws IOException, SQLException, InterruptedException {
        if (IndexDatabase.h2()) {
            var source = IndexDatabase.tasks();
            return JSON.writeValueAsString(restore ? H2Archive.restore(source, dataRoot(), archive)
                    : H2Archive.backup(source, dataRoot(), archive));
        }
        return JSON.writeValueAsString(DatabaseExtension.installed().archive(dataRoot(), archive, restore));
    }

    static String gc(String name, int days, boolean apply) throws IOException, SQLException {
        try (var http = transport(); var index = index(http)) {
            return JSON.writeValueAsString(index.gc(name, days, apply));
        }
    }

    static String delete(String source, String collection, String key) throws IOException, SQLException {
        try (var transport = transport(); var index = index(transport)) {
            return JSON.writeValueAsString(index.delete(collection, source, key));
        }
    }

    static String cancel(String id) throws IOException, SQLException {
        try (var transport = transport(); var index = index(transport)) {
            String status = index.cancel(UUID.fromString(id));
            return JSON.writeValueAsString(java.util.Map.of("id", id, "status", status));
        }
    }

    static String retry(String id, String key) throws IOException, SQLException {
        try (var transport = transport(); var index = index(transport)) {
            return JSON.writeValueAsString(index.retry(UUID.fromString(id), key, System.getProperty("user.name", "local")));
        }
    }

    static String job(String id) throws IOException, SQLException {
        try (var transport = transport(); var index = index(transport)) {
            return JSON.writeValueAsString(index.getJob(UUID.fromString(id)));
        }
    }

    static String review(String[] args) throws IOException, SQLException {
        UUID id = UUID.fromString(args[2]);
        if (args.length == 3 && args[1].equals("get")) {
            try (var transport = transport(); var index = index(transport)) {
                return JSON.writeValueAsString(index.decision(id));
            }
        }
        var decision = switch (args[1]) {
            case "approve" -> Decision.APPROVE;
            case "reject" -> Decision.REJECT;
            default -> throw new IllegalArgumentException("Expected review approve, reject or get");
        };
        var options = new java.util.HashMap<String, String>();
        for (int i = 3; i < args.length; i += 2) {
            if (i + 1 >= args.length || !List.of("--actor", "--reason", "--idempotency-key", "--report-hash").contains(args[i])
                    || options.putIfAbsent(args[i], args[i + 1]) != null) {
                throw new IllegalArgumentException("Invalid or repeated review option");
            }
        }
        try (var transport = transport(); var index = index(transport)) {
            return JSON.writeValueAsString(index.review(id, options.get("--report-hash"),
                options.getOrDefault("--actor", System.getProperty("user.name", "local")),
                options.getOrDefault("--idempotency-key", "job:" + id), decision == Decision.APPROVE, options.get("--reason")));
        }
    }

    static void serve(String[] args) throws IOException, InterruptedException, SQLException {
        boolean startWorker = args[args.length - 1].equals("--worker");
        int end = args.length - (startWorker ? 1 : 0);
        if (end != 1 && !(end == 3 && args[1].equals("--port"))) throw new IllegalArgumentException("Invalid serve flags");
        int port = end == 1 ? 8080 : Integer.parseInt(args[2]);
        if (startWorker && CloudEmbeddings.selected(System.getenv())) {
            throw new IllegalArgumentException("cloud indexing is paused");
        }
        var config = config();
        var db = IndexDatabase.tasks();
        try (var keeper = !startWorker && IndexDatabase.h2() ? db.getConnection() : null;
             var transport = transport(); var index = JDocIndex.openBound(config, db, client(transport));
             var worker = startWorker ? JDocIndex.workerBound(config, db, index.binding()) : null;
             var api = new IndexHttpServer(index, port, System.getenv("DOCINDEX_HTTP_TOKEN"),
                     System.getenv("DOCINDEX_HTTP_BIND"), sharedAuth())) {
            if (index.binding().readOnly()) {
                new JdbcCatalog(db, config, index.binding()).reopen(required("DOCINDEX_EMBEDDING_COLLECTION"));
            }
            if (startWorker) worker.start();
            api.start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                api.close();
                if (worker != null) worker.close();
            }, "docindex-http-stop"));
            System.err.println("JDocIndex HTTP listening on " + api.host() + ":" + api.port() + ", worker=" + startWorker);
            new java.util.concurrent.CountDownLatch(1).await();
        }
    }

    static void worker() throws IOException, InterruptedException {
        if (CloudEmbeddings.selected(System.getenv())) throw new IllegalArgumentException("cloud indexing is paused");
        try (var transport = transport();
             var worker = JDocIndex.workerBound(config(), IndexDatabase.tasks(), client(transport))) {
            WorkerProcess.run(worker);
        }
    }

    private static boolean sharedAuth() {
        return switch (System.getenv().getOrDefault("DOCINDEX_HTTP_AUTH", "static")) {
            case "static" -> false;
            case "jdbc" -> true;
            default -> throw new IllegalArgumentException("unknown HTTP authentication mode");
        };
    }

    private static JDocIndex.DocumentIndexer index(HttpClient http) throws IOException {
        return JDocIndex.openBound(config(), IndexDatabase.tasks(), client(http));
    }

    private static JDocIndex.Config config() throws IOException {
        var pipeline = IndexPipeline.fromEnvironment();
        var options = new JDocIndex.Options(pipeline.maxChunkCodePoints(), pipeline.policy(), pipeline.ocr().tessdata(),
                String.join("+", pipeline.ocr().languages()), pipeline.excelProvider() != null, pipeline.external());
        return new JDocIndex.Config(namespace(), dataRoot(),
                URI.create(System.getenv().getOrDefault("DOCINDEX_OLLAMA_URL", "http://127.0.0.1:11434")),
                configuredModel(), options);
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
        if (CloudEmbeddings.selected(System.getenv()) && !IndexDatabase.h2()) {
            throw new IllegalArgumentException("offline cloud profile requires H2");
        }
        return binding(transport, System.getenv());
    }

    static int number(java.util.Map<String, String> env, String key, int fallback, int low, int high) {
        String value = env.getOrDefault("DOCINDEX_EMBEDDING_" + key, Integer.toString(fallback));
        try {
            int parsed = Integer.parseInt(value);
            if (parsed >= low && parsed <= high) return parsed;
        } catch (NumberFormatException invalid) {
            // Use a fixed message, never copy an environment value into an exception.
        }
        throw new IllegalArgumentException("invalid DOCINDEX_EMBEDDING_" + key);
    }

    private static JobEmbeddings compatible(HttpClient transport, java.util.Map<String, String> env, String model) {
        if (CloudEmbeddings.selected(env) || "true".equals(env.get("DOCINDEX_SILICONFLOW_ENABLED"))) {
            return CloudEmbeddings.open(transport, env, false);
        }
        var endpoint = new JsonEndpoint(URI.create(env.getOrDefault("DOCINDEX_EMBEDDING_URL", "")),
                transport, env.get("DOCINDEX_EMBEDDING_KEY"), Duration.ofSeconds(15), 2,
                number(env, "RPS", 0, 0, 1_000_000));
        var source = OpenAiModels.open(endpoint, model, env.getOrDefault("DOCINDEX_EMBEDDING_REVISION", ""),
                number(env, "DIMENSIONS", 0, 1, 65536), number(env, "BATCH", 16, 1, 16));
        var encoder = new EmbeddingModel(source.identity(), source.dimensions(), source.batchSize(), texts -> {
            try {
                return source.embed(texts);
            } catch (JsonEndpoint.Status error) {
                // Only a response from the embedding endpoint identifies this dependency.
                if (error.code == 502 || error.code == 503 || error.code == 504) {
                    throw new JobEmbeddings.VectorUnavailable();
                }
                throw error;
            }
        });
        return JobEmbeddings.fixed("openai", model, encoder);
    }

    public static JobEmbeddings binding(HttpClient transport, java.util.Map<String, String> env) {
        String provider = env.getOrDefault("DOCINDEX_EMBEDDING_PROVIDER", "ollama");
        String model = configuredModel(env);
        if (!"legacy".equals(env.getOrDefault("DOCINDEX_EVIDENCE_PROFILE", "legacy")) && !"local".equals(provider)) {
            throw new IllegalArgumentException("Structured evidence requires local embeddings");
        }
        return switch (provider) {
            case "ollama" -> dev.docindex.app.OllamaJobs.nativeClient(new OllamaEmbeddingClient(
                    URI.create(env.getOrDefault("DOCINDEX_OLLAMA_URL", "http://127.0.0.1:11434")),
                    transport, Duration.ofSeconds(30), 4 * 1024 * 1024, 16, 1));
            case "local" -> JobEmbeddings.fixed(provider, model, EmbeddingModel.characterNgrams(512));
            case "openai" -> compatible(transport, env, model);
            default -> throw new IllegalArgumentException("Unknown embedding provider");
        };
    }

    private record DoctorReport(boolean ready, String java, String dataDirectory, boolean directoryWritable,
                                IndexDatabase.Health postgres, ModelHealth ollama, ParserHealth parser, String embeddingProvider) {
    }

    public record ParserHealth(boolean ready, String profile, List<String> ocrLanguages, String minerU, String error) {
    }

    private record ModelHealth(String modelId, Profile profile, String error) {
    }
}
