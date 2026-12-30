package dev.docindex.app;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.app.jdbc.*;


import dev.docindex.task.TaskStore.*;
import dev.docindex.task.TaskDispatcher;

import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.ReviewPolicy;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex.Action;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Java 25 entry points. All injected resources remain owned by the caller. */
public final class JDocIndex {
    private JDocIndex() {}

    public record Options(int chunkLimit, ReviewPolicy policy, Path tessdata, String languages, boolean excelCells,
                          PythonParser external) implements TaskSettings.Options {
        public Options(int chunkLimit, ReviewPolicy policy, Path tessdata, String languages, boolean excelCells) {
            this(chunkLimit, policy, tessdata, languages, excelCells, null);
        }
        public Options {
            Objects.requireNonNull(policy);
            if (chunkLimit < 1) throw new IllegalArgumentException("Invalid chunk budget");
        }
        public static Options defaults() {
            return new Options(2048, ReviewPolicy.MANUAL, null, "chi_sim+eng", false);
        }
        IndexPipeline pipeline() throws IOException {
            return TaskSettings.pipeline(this);
        }
    }

    public record Config(String namespace, Path directory, URI ollama, String model, JDocIndex.Options options) implements TaskSettings {
        public Config {
            if (namespace == null || namespace.isBlank() || namespace.length() > 256 || model == null || model.isBlank()) {
                throw new IllegalArgumentException("Namespace and model required");
            }
            directory = directory.toAbsolutePath().normalize();
            Objects.requireNonNull(ollama);
            Objects.requireNonNull(options);
        }
    }

    @FunctionalInterface
    public interface Source extends dev.docindex.task.TaskStore.Source {
        /** The library closes the stream returned by open after snapshotting it. */
        InputStream open() throws IOException;
    }

    public static DocumentProcessor processor(Options options) {
        return new DocumentProcessor(Objects.requireNonNull(options));
    }

    public static final class DocumentProcessor implements AutoCloseable {
        private final Options options;
        private volatile boolean closed;
        private DocumentProcessor(Options options) { this.options = options; }

        /** Parse only. The returned directory contains document.md and the original parsing evidence. */
        public Path parse(Path file, Path output) throws IOException, InterruptedException {
            if (closed) throw new IllegalStateException("Processor closed");
            Path work = output.resolve(".work");
            return JobArtifacts.processor(work.resolve("snapshots"), work.resolve("attempts"), options.pipeline())
                    .parse(file, output);
        }

        public Path process(Path file, Path output) throws IOException, InterruptedException {
            return process(file.getFileName().toString(), () -> Files.newInputStream(file), output);
        }

        public Path process(String name, Source source, Path output) throws IOException, InterruptedException {
            if (closed) throw new IllegalStateException("Processor closed");
            var pipeline = options.pipeline();
            Path work = output.resolve(".work");
            var processor = JobArtifacts.processor(work.resolve("snapshots"), work.resolve("attempts"), pipeline);
            var snapshot = capture(work.resolve("snapshots"), name, source);
            return processor.processSnapshot(snapshot, output, new Scope("local", "preview", UUID.randomUUID().toString(), 1));
        }

        @Override public void close() { closed = true; }
    }

    static dev.docindex.api.InputSnapshot capture(Path root, String name, Source source) throws IOException {
        return JobArtifacts.capture(root, name, source);
    }

    /** Explicit schema operation, never called on open or worker construction. */
    public static void migrateJobs(DataSource db) throws SQLException { JdbcJobs.install(db); }

    public static JdbcJobs jobs(DataSource db, Path directory, String namespace, String collection,
                                Options options, EmbeddingModel model) {
        return new JdbcJobs(db, directory, namespace, collection, options, model);
    }

    /** Offline import into a provisioned H2 database with a separate managed directory. */
    public static int importPostgres(DataSource source, Path sourceRoot, DataSource target, Config destination,
                                     EmbeddingModel model, String collection) throws IOException, SQLException {
        return DatabaseExtension.installed().importData(source, sourceRoot, target, destination,
                JobEmbeddings.fixed("custom", destination.model(), model), collection);
    }

    /** Offline cutover of published H2 heads into a matching, provisioned PostgreSQL collection. */
    public static int syncH2(DataSource source, Path sourceRoot, DataSource target, Config destination,
                             String collection) throws IOException, SQLException {
        return DatabaseExtension.installed().syncH2(source, sourceRoot, target, destination, collection);
    }

    public static int migrate(DataSource db) {
        try {
            return TaskBackend.resolve(db).migrate(db);
        } catch (SQLException e) { throw new IllegalStateException("task migration failed", e); }
    }

    public static DocumentIndexer open(Config config, DataSource db, HttpClient http) {
        return openBound(config, db, dev.docindex.app.OllamaJobs.nativeClient(client(config, http)));
    }

    public static DocumentIndexer openWithModel(Config config, DataSource db, EmbeddingModel model) {
        return openBound(config, db, JobEmbeddings.fixed("custom", config.model(), model));
    }

    public static DocumentIndexer openBound(Config config, DataSource db, JobEmbeddings binding) {
        return new DocumentIndexer(config, db, binding);
    }

    private static OllamaEmbeddingClient client(Config config, HttpClient http) {
        return new OllamaEmbeddingClient(config.ollama(), http, Duration.ofSeconds(30), 4 * 1024 * 1024, 16, 1);
    }

    /** A committed job snapshot. Until preparation finishes, chunkCount may be zero. */
    public record JobProgress(UUID jobId, long generation, long dispatchSeq, String status, String stage,
                              int completedChunks, int chunkCount, String errorCode, String qualityReportSha256,
                              boolean active) {
        static JobProgress from(JobInfo job) {
            return new JobProgress(job.id(), job.generation(), job.dispatchSeq(), job.status(), job.stage(),
                    job.completedChunks(), job.chunkCount(), job.errorCode(), job.qualityReportSha256(), job.active());
        }

        public boolean terminal() {
            return switch (status) {
                case "PUBLISHED", "FAILED", "CANCELLED", "SUPERSEDED", "PURGED", "PURGING" -> true;
                default -> false;
            };
        }
    }

    public interface Subscription extends AutoCloseable {
        /** Completes after observation stops. A failed query or callback completes this stage exceptionally. */
        CompletionStage<Void> completion();

        /** Stop observing without cancelling the job. An in-flight read or callback may finish. */
        @Override void close();
    }

    public record ScanResult(UUID scanId, int files, int pruned) {}
    public record GcResult(boolean applied, int candidates, int purged, int expiredCacheEntries) {}

    public static final class CollectionLimit extends SQLException {
        public CollectionLimit() { super("COLLECTION_LIMIT", "53000"); }
    }

    public static final class DocumentIndexer implements AutoCloseable {
        private final Config config;
        private final DataSource db;
        private final JobEmbeddings binding;
        private final HashSet<ProgressSubscription> subscriptions = new HashSet<>();
        private volatile boolean closed;

        private DocumentIndexer(Config config, DataSource db, JobEmbeddings binding) {
            this.config = Objects.requireNonNull(config);
            this.db = Objects.requireNonNull(db);
            this.binding = Objects.requireNonNull(binding);
        }

        private final java.util.Map<String, ProjectionProvider.Managed> managed = new java.util.HashMap<>();
        private Path projectionRoot = System.getenv("DOCINDEX_LUCENE_DIR") instanceof String dir && !dir.isBlank()
                ? Path.of(dir) : null;

        public synchronized void enableProjections(Path root) {
            if (session != null) throw new SecurityException("host only");
            if (closed || !managed.isEmpty()) throw new IllegalStateException("configure before searching");
            projectionRoot = Objects.requireNonNull(root);
        }

        private synchronized JdbcRagIndex.Projection automatic(String collection) throws SQLException, IOException {
            if (closed) throw new IllegalStateException("closed");
            if (projectionRoot == null || !(store() instanceof TaskBackend.Projected)) return null;
            var cached = managed.get(collection);
            if (cached != null) return cached;
            try (var c = db.getConnection()) {
                if (TaskSnapshot.generation(c, TaskSnapshot.scope(config.namespace(), collection)) == null) return null;
            }
            var factory = java.util.ServiceLoader.load(ProjectionProvider.class).findFirst()
                    .orElseThrow(() -> new IOException("Missing task projection provider"));
            String scope = TaskSnapshot.scope(config.namespace(), collection);
            String key = UUID.nameUUIDFromBytes(scope.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            var projection = factory.open(db, config.namespace(), collection, projectionRoot.resolve(key));
            try {
                if (!scope.equals(projection.scopeId())) throw new IOException("projection scope mismatch");
                projection.refresh();
                managed.put(collection, projection);
                return projection;
            } finally {
                if (!managed.containsKey(collection)) projection.close();
            }
        }

        private DocumentIndexer host;
        private JdbcRagKeys.Session session;
        private String boundCollection;
        private final java.util.concurrent.ConcurrentMap<String, JdbcRagIndex.Projection>
                projections = new java.util.concurrent.ConcurrentHashMap<>();

        /** Register a caller-owned live or immutable projection. Pass null to restore exact search. */
        public void projection(String name, JdbcRagIndex.Projection snapshot) throws SQLException {
            require(name, "", Action.JOB_QUERY);
            projected();
            if (snapshot == null) projections.remove(name);
            else {
                if (!TaskSnapshot.scope(config.namespace(), name).equals(snapshot.scopeId()))
                    throw new IllegalArgumentException("projection scope mismatch");
                projections.put(name, snapshot);
            }
        }

        /** Administrative operation. Provision JdbcRagKeys.install(db) on the PostgreSQL database first. */
        public JdbcRagKeys jobKeys(String name) throws SQLException {
            if (session != null) throw new SecurityException("host only");
            return store().keys(name);
        }

        public DocumentIndexer authorized(String name, String token) throws SQLException {
            var credential = jobKeys(name).session(token);
            try (var c = database().getConnection()) { credential.verify(c, config.namespace(), name); }
            var client = new DocumentIndexer(config, db, binding);
            client.host = this;
            client.session = credential;
            client.boundCollection = name;
            client.store();
            return client;
        }

        public JdbcRagKeys.Permit reserveRequest(int concurrent, int rpm) throws SQLException {
            if (session == null) throw new SecurityException("shared credential required");
            return session.reserve(config.namespace(), boundCollection, concurrent, rpm);
        }

        private final int concurrency = limit("DOCINDEX_COLLECTION_CONCURRENCY", 1024);
        private final int rpm = limit("DOCINDEX_COLLECTION_RPM", 1000000);

        private static int limit(String key, int max) {
            int value = Integer.parseInt(System.getenv().getOrDefault(key, "0"));
            if (value < 0 || value > max) throw new IllegalArgumentException(key);
            return value;
        }

        private RequestLease admit(String name, String action) throws SQLException {
            int cost = JdbcRagKeys.operationCost(action);
            if (session != null && !boundCollection.equals(name)) throw new SecurityException("collection denied");
            var permit = session == null
                    ? JdbcRagKeys.reserveHost(database(), config.namespace(), name, concurrency, rpm, cost)
                    : session.reserve(config.namespace(), name, concurrency, rpm, cost);
            if (permit == null) throw new CollectionLimit();
            return new RequestLease(permit);
        }

        private RequestLease admitJob(UUID id, String action) throws SQLException {
            return admit(session == null ? store().collectionOf(id) : boundCollection, action);
        }

        private JdbcRagKeys.Policy require(String name, String source, Action action) throws SQLException {
            if (session == null) return null;
            if (!boundCollection.equals(name)) throw new SecurityException("collection denied");
            try (var c = database().getConnection()) {
                var policy = session.verify(c, config.namespace(), name);
                if (!policy.permits(source, action)) throw new SecurityException("operation denied");
                return policy;
            }
        }

        private TaskBackend.Managed tasks;

        private synchronized TaskBackend.Managed store() throws SQLException {
            database();
            if (tasks == null) tasks = TaskBackend.resolve(db).open(db, new TaskBackend.Context(config, binding, session));
            return tasks;
        }

        private TaskBackend.Projected projected() throws SQLException {
            if (store() instanceof TaskBackend.Projected projected) return projected;
            throw new UnsupportedOperationException("backend uses native retrieval");
        }

        public JobEmbeddings binding() { return binding; }

        private DataSource database() {
            if (closed) throw new IllegalStateException("Indexer closed");
            return db;
        }

        public CollectionProfile createCollection(String name) throws SQLException, IOException, InterruptedException {
            if (session != null) throw new SecurityException("host only");
            return store().create(name);
        }

        public IngestResult submit(String collection, String key, String request, Path file)
                throws IOException, SQLException {
            return submit(collection, key, request, file.getFileName().toString(), () -> Files.newInputStream(file));
        }

        public IngestResult submit(String collection, String key, String request,
                                                         String name, Source source) throws IOException, SQLException {
            try (var lease = admit(collection, "SUBMIT")) {
                require(collection, key, Action.JOB_SUBMIT);
                return store().submit(collection, key, request, name, source);
            }
        }

        public JobInfo getJob(UUID id) throws SQLException {
            try (var lease = admitJob(id, "STATUS")) {
                return store().info(id);
            }
        }

        /** Observe the initial snapshot and subsequent changes at one-second intervals. */
        public Subscription subscribe(UUID id, Consumer<? super JobProgress> listener) throws SQLException {
            return subscribe(id, Duration.ofSeconds(1), listener);
        }

        /**
         * Reads the initial snapshot synchronously in this indexer's namespace. Callbacks run serially
         * on a dedicated virtual thread outside database transactions. Intermediate changes between
         * reads may coalesce. Terminal snapshots end the subscription, REVIEW_REQUIRED does not.
         */
        public Subscription subscribe(UUID id, Duration interval, Consumer<? super JobProgress> listener)
                throws SQLException {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(listener, "listener");
            if (interval.compareTo(Duration.ofMillis(1)) < 0) {
                throw new IllegalArgumentException("Progress interval must be at least one millisecond");
            }
            ProgressSubscription.Reader read = () -> JobProgress.from(getJob(id));
            var initial = read.snapshot();
            synchronized (subscriptions) {
                database(); // close() may have raced the initial query.
                var subscription = new ProgressSubscription(initial, interval, read, listener);
                subscriptions.add(subscription);
                subscription.completion().whenComplete((ignored, error) -> {
                    synchronized (subscriptions) {
                        subscriptions.remove(subscription);
                    }
                });
                return subscription;
            }
        }

        public ScanResult scan(Path root, String name, boolean prune) throws SQLException, IOException {
            if (session != null) throw new SecurityException("host only");
            try (var lease = admit(name, "SCAN")) {
                var result = store().scan(root, name, prune);
                return new ScanResult(result.scanId(), result.files(), result.pruned());
            }
        }

        public GcResult gc(String name, int days, boolean apply) throws SQLException, IOException {
            if (session != null) throw new SecurityException("host only");
            if (days < 0) throw new IllegalArgumentException("invalid retention");
            try (var lease = admit(name, "GC")) {
                var result = store().gc(name, days, apply);
                return new GcResult(result.applied(), result.candidates(), result.purged(), result.expiredCacheEntries());
            }
        }

        public String cancel(UUID id) throws SQLException {
            try (var lease = admitJob(id, "CANCEL")) {
                return store().cancel(id);
            }
        }

        public Recovery retry(UUID id, String request, String actor) throws SQLException {
            try (var lease = admitJob(id, "RETRY")) {
                return store().retry(id, request, actor);
            }
        }

        public Review review(UUID id, String hash, String actor, String request,
                                               boolean approve, String reason) throws SQLException {
            try (var lease = admitJob(id, "REVIEW")) {
                return store().review(id, hash, actor, Objects.requireNonNull(request), approve, reason);
            }
        }

        public Deletion delete(String collection, String key, String request) throws SQLException {
            try (var lease = admit(collection, "DELETE")) {
                require(collection, key, Action.JOB_DELETE);
                return store().delete(collection, key, request);
            }
        }

        public Review decision(UUID id) throws SQLException {
            try (var lease = admitJob(id, "STATUS")) {
                return store().decision(id).orElse(null);
            }
        }

        /** Revalidate the whole manifest before and after consuming a previously returned candidate set. */
        public void recheck(String collection, TaskSearch.Manifest manifest) throws IOException, SQLException {
            try (var lease = admit(collection, "SEARCH")) {
                require(collection, "", Action.JOB_QUERY);
                if (!(store() instanceof JdbcCatalog catalog)) throw new IllegalArgumentException("strict search requires H2");
                catalog.recheck(collection, manifest);
            }
        }

        public List<TaskSearch.Result> strict(String collection, String query, TaskSearch.Manifest manifest,
                                               int limit, int vector) throws IOException, SQLException, InterruptedException {
            return strict(collection, query, manifest, limit, vector, null);
        }

        public List<TaskSearch.Result> strict(String collection, String query, TaskSearch.Manifest manifest,
                                               int limit, int vector, TaskSearch.QueryEncoding encoding)
                throws IOException, SQLException, InterruptedException {
            try (var lease = admit(collection, "SEARCH"); var timer = dev.docindex.core.parser.StageTimer.SEARCH.start()) {
                require(collection, "", Action.JOB_QUERY);
                if (!(store() instanceof JdbcCatalog catalog)) throw new IllegalArgumentException("strict search requires H2");
                return catalog.strict(collection, query, manifest, limit, vector, encoding);
            } catch (IOException | SQLException | InterruptedException | RuntimeException failure) {
                if (encoding != null) encoding.close();
                throw failure;
            }
        }

        public List<TaskSearch.Result> advanced(String collection, String query, TaskSearch.Options options,
                dev.docindex.rag.Retrieval.Reranker reranker) throws IOException, SQLException, InterruptedException {
            try (var lease = admit(collection, "SEARCH"); var timer = dev.docindex.core.parser.StageTimer.SEARCH.start()) {
                require(collection, "", Action.JOB_QUERY);
                if (!(store() instanceof TaskBackend.Advanced engine)) throw new UnsupportedOperationException();
                return engine.advanced(collection, query, options, reranker);
            }
        }

        public List<SearchHit> search(String collection, String query, int limit)
                throws IOException, SQLException, InterruptedException {
            try (var lease = admit(collection, "SEARCH"); var timer = dev.docindex.core.parser.StageTimer.SEARCH.start()) {
                require(collection, "", Action.JOB_QUERY);
                var snapshot = projections.get(collection);
                if (snapshot == null && host != null) snapshot = host.projections.get(collection);
                if (snapshot == null) snapshot = (host == null ? this : host).automatic(collection);
                var hits = snapshot == null ? store().search(collection, query, limit)
                        : projected().search(collection, query, limit, snapshot);
                return hits;
            }
        }

        @Override public void close() {
            synchronized (subscriptions) {
                closed = true;
                subscriptions.forEach(ProgressSubscription::close);
                subscriptions.clear();
            }
            synchronized (this) {
                IOException error = null;
                for (var projection : managed.values()) {
                    try { projection.close(); }
                    catch (IOException failure) {
                        if (error == null) error = failure;
                        else error.addSuppressed(failure);
                    }
                }
                managed.clear();
                if (error != null) throw new java.io.UncheckedIOException(error);
            }
        }
    }

    public static WorkerRuntime worker(Config config, DataSource db, HttpClient http) {
        return workerBound(config, db, dev.docindex.app.OllamaJobs.nativeClient(client(config, http)));
    }

    public static WorkerRuntime workerWithModel(Config config, DataSource db, EmbeddingModel model) {
        return workerBound(config, db, JobEmbeddings.fixed("custom", config.model(), model));
    }

    public static WorkerRuntime workerBound(Config config, DataSource db, JobEmbeddings binding) {
        return new WorkerRuntime(config, db, binding, null);
    }

    /**
     * Borrows the host executor for index jobs. Dispatch, scheduler heartbeats and parser supervision
     * stay independent. Start explicitly and close the worker before shutting down host resources.
     * The executor must run accepted tasks or throw on rejection.
     */
    public static WorkerRuntime worker(Config config, DataSource db, HttpClient http, Executor executor) {
        return new WorkerRuntime(config, db, dev.docindex.app.OllamaJobs.nativeClient(client(config, http)),
                Objects.requireNonNull(executor, "executor"));
    }

    /** The factory opens its consumer lazily when start is called. */
    public static WorkerRuntime worker(TaskDispatcher.Factory factory) {
        return new WorkerRuntime(Objects.requireNonNull(factory), null);
    }

    public static final class WorkerRuntime implements AutoCloseable {
        private final TaskDispatcher.Factory factory;
        private final Executor executor;
        private TaskDispatcher scheduler;
        private final java.util.List<Thread> dispatchers = new java.util.ArrayList<>();
        private volatile boolean stopped;
        private volatile String error;
        private volatile String shutdownError;

        public record Shutdown(boolean closeFinished, int liveDispatchers, String failure) {
            public boolean clean() { return closeFinished && liveDispatchers == 0 && failure == null; }
        }

        public synchronized Shutdown shutdownStatus() {
            return new Shutdown(terminated.getCount() == 0,
                    (int) dispatchers.stream().filter(Thread::isAlive).count(), shutdownError);
        }
        private final java.util.concurrent.ConcurrentMap<Thread, String> laneErrors =
                new java.util.concurrent.ConcurrentHashMap<>();

        private WorkerRuntime(Config config, DataSource db, JobEmbeddings binding, Executor executor) {
            Objects.requireNonNull(config);
            Objects.requireNonNull(db);
            Objects.requireNonNull(binding);
            this.executor = executor;
            this.factory = lanes -> {
                try {
                    var delegate = TaskBackend.resolve(db).start(db, config, binding, executor, lanes);
                    return new TaskDispatcher() {
                        public int dispatchThreads() { return delegate.dispatchThreads(); }
                        public boolean dispatch() throws IOException, InterruptedException {
                            try { return delegate.dispatch(); }
                            catch (SQLException e) { throw new IOException("Task dispatch failed", e); }
                        }
                        public void close() throws IOException {
                            try { delegate.close(); }
                            catch (SQLException e) { throw new IOException("Task cleanup failed", e); }
                        }
                    };
                } catch (SQLException e) { throw new IOException("cannot start task backend", e); }
            };
        }

        private WorkerRuntime(TaskDispatcher.Factory factory, Executor executor) {
            this.factory = factory;
            this.executor = executor;
        }

        public void start() throws IOException {
            try {
                start(Integer.parseInt(System.getenv().getOrDefault("DOCINDEX_WORKER_THREADS", "1")));
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("DOCINDEX_WORKER_THREADS must be 1..64", invalid);
            }
        }

        /** Maximum simultaneous jobs per runtime. Shared host resources must be thread-safe. */
        public synchronized void start(int parallelism) throws IOException {
            if (parallelism < 1 || parallelism > 64) {
                throw new IllegalArgumentException("DOCINDEX_WORKER_THREADS must be 1..64");
            }
            if (stopped || !dispatchers.isEmpty()) throw new IllegalStateException("Worker cannot be started twice");
            if (executor instanceof ExecutorService service && service.isShutdown()) {
                throw new IllegalStateException("Host executor already shut down");
            }
            scheduler = Objects.requireNonNull(factory.start(parallelism));
            try {
                int lanes = scheduler.dispatchThreads();
                if (lanes < 1 || lanes > parallelism) throw new IllegalStateException("Invalid dispatch concurrency");
                for (int i = 0; i < lanes; i++) {
                    var thread = Thread.ofVirtual().name("docindex-dispatch-" + i).unstarted(this::dispatch);
                    dispatchers.add(thread);
                    thread.start();
                }
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private final java.util.concurrent.CountDownLatch terminated = new java.util.concurrent.CountDownLatch(1);

        /** Wait for close to finish its bounded shutdown, including scheduler cleanup. */
        public void awaitTermination() throws InterruptedException { terminated.await(); }

        private void dispatch() {
            try {
                while (!stopped) {
                    try {
                        boolean ran = scheduler.dispatch();
                        laneErrors.remove(Thread.currentThread());
                        if (!ran) Thread.sleep(250);
                    } catch (IOException | RuntimeException failure) {
                        String state = failure.getCause() instanceof SQLException sql ? sql.getSQLState() : null;
                        laneErrors.put(Thread.currentThread(), state == null ? "JOB_FAILURE" : state);
                        Thread.sleep(1000);
                    }
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }

        public String lastDispatchSqlState() {
            return laneErrors.values().stream().findFirst().orElse(error);
        }

        @Override public synchronized void close() {
            if (stopped) return;
            stopped = true;
            try {
                dispatchers.forEach(Thread::interrupt);
                if (scheduler != null) {
                    try { scheduler.close(); }
                    catch (IOException failure) {
                        error = shutdownError = failure.getCause() instanceof SQLException sql
                                ? Objects.toString(sql.getSQLState(), "CLOSE_FAILED") : "CLOSE_FAILED";
                    } catch (RuntimeException failure) {
                        shutdownError = "CLOSE_FAILED";
                        throw failure;
                    }
                }
                long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
                for (var thread : dispatchers) {
                    if (thread == Thread.currentThread()) continue;
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    try { thread.join(Duration.ofNanos(remaining)); }
                    catch (InterruptedException e) {
                        shutdownError = "CLOSE_INTERRUPTED";
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            } finally { terminated.countDown(); }
        }
    }
}
