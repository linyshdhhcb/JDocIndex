package dev.docindex.app;

import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.ReviewPolicy;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.adapters.JdbcRagKeys;
import dev.docindex.rag.adapters.JdbcRagIndex.Action;
import dev.docindex.job.dbscheduler.DbSchedulerWorker;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresCollections.CollectionProfile;
import dev.docindex.store.postgres.PostgresCollections.SearchHit;
import dev.docindex.store.postgres.PostgresIndexWork;
import dev.docindex.store.postgres.PostgresIngestRequests;
import dev.docindex.store.postgres.PostgresOutbox;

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

    public record Options(int chunkLimit, ReviewPolicy policy, Path tessdata, String languages, boolean excelCells) {
        public Options {
            Objects.requireNonNull(policy);
            if (chunkLimit < 1) throw new IllegalArgumentException("Invalid chunk budget");
        }
        public static Options defaults() {
            return new Options(2048, ReviewPolicy.MANUAL, null, "chi_sim+eng", false);
        }
        IndexPipeline pipeline() throws IOException {
            var ocr = tessdata == null ? OcrProfile.disabled() : OcrProfile.load(tessdata, languages);
            return new IndexPipeline(ocr, chunkLimit, excelCells ? IndexPipeline.excelReader().version() : null, policy);
        }
    }

    public record Config(String namespace, Path directory, URI ollama, String model, Options options) {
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
    public interface Source {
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
        try (var stream = source.open()) {
            return new LocalInputSnapshotStore(root, DocIndexMain.MAX_INPUT_BYTES).capture(stream, name);
        }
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
        return PostgresMigration.run(source, sourceRoot, target, destination,
                JobEmbeddings.fixed("custom", destination.model(), model), collection);
    }

    public static int migrate(DataSource db) {
        try {
            if (!JdbcCatalog.portable(db)) return IndexDatabase.migrate(db);
            boolean installed;
            try (var c = db.getConnection(); var r = c.getMetaData().getTables(null, c.getSchema(), "%", null)) {
                installed = false;
                while (r.next()) if ("jdi_catalog_v1".equalsIgnoreCase(r.getString("TABLE_NAME"))) installed = true;
            }
            migrateJobs(db);
            dev.docindex.rag.adapters.JdbcRagKeys.install(db);
            return installed ? 0 : 1;
        } catch (SQLException e) { throw new IllegalStateException("task migration failed", e); }
    }

    public static DocumentIndexer open(Config config, DataSource db, HttpClient http) {
        return openBound(config, db, JobEmbeddings.nativeClient(client(config, http)));
    }

    public static DocumentIndexer openWithModel(Config config, DataSource db, EmbeddingModel model) {
        return openBound(config, db, JobEmbeddings.fixed("custom", config.model(), model));
    }

    static DocumentIndexer openBound(Config config, DataSource db, JobEmbeddings binding) {
        return new DocumentIndexer(config, db, binding);
    }

    private static OllamaEmbeddingClient client(Config config, HttpClient http) {
        return new OllamaEmbeddingClient(config.ollama(), http, Duration.ofSeconds(30), 4 * 1024 * 1024, 16, 1);
    }

    /** A committed job snapshot. Until preparation finishes, chunkCount may be zero. */
    public record JobProgress(UUID jobId, long generation, long dispatchSeq, String status, String stage,
                              int completedChunks, int chunkCount, String errorCode, String qualityReportSha256,
                              boolean active) {
        static JobProgress from(PostgresIngestRequests.JobInfo job) {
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

        private JdbcRagKeys.Session session;
        private String boundCollection;

        /** Administrative operation. Provision JdbcRagKeys.install(db) on the PostgreSQL database first. */
        public JdbcRagKeys jobKeys(String name) throws SQLException {
            if (session != null) throw new SecurityException("host only");
            if (catalog() != null) return catalog.keys(name);
            var p = collection(name);
            if (!p.usesProvider(binding.provider())) throw new IllegalArgumentException("provider mismatch");
            return new JdbcRagKeys(db, binding.portable(new JobEmbeddings.Profile(p.modelId(), p.modelDigest(), p.dimensions())));
        }

        public DocumentIndexer authorized(String name, String token) throws SQLException {
            var credential = jobKeys(name).session(token);
            try (var c = database().getConnection()) { credential.verify(c, config.namespace(), name); }
            var client = new DocumentIndexer(config, db, binding);
            client.session = credential;
            client.boundCollection = name;
            if (client.catalog() != null) client.catalog.restrict(credential);
            return client;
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

        private void checkJob(UUID id, Action action) throws SQLException {
            if (session != null) {
                var job = new PostgresIngestRequests(database()).requireJob(config.namespace(), id);
                require(job.collection(), job.sourceKey(), action);
            }
        }

        private volatile Boolean portable;
        private JdbcCatalog catalog;

        synchronized JdbcCatalog catalog() throws SQLException {
            database();
            if (portable == null) {
                portable = JdbcCatalog.portable(db);
                if (portable) catalog = new JdbcCatalog(db, config, binding);
            }
            return catalog;
        }

        JobEmbeddings binding() { return binding; }

        private DataSource database() {
            if (closed) throw new IllegalStateException("Indexer closed");
            return db;
        }

        private CollectionProfile collection(String name) throws SQLException {
            return new PostgresCollections(database()).require(config.namespace(), name);
        }

        public CollectionProfile createCollection(String name) throws SQLException, IOException, InterruptedException {
            if (session != null) throw new SecurityException("host only");
            if (catalog() != null) return catalog.create(name);
            var store = new PostgresCollections(database());
            var client = binding;
            var model = client.probe(config.model());
            return store.create(config.namespace(), name, model.modelId(), model.digest(), model.dimensions(),
                    client.contextLength(model), client.provider());
        }

        public PostgresIngestRequests.IngestResult submit(String collection, String key, String request, Path file)
                throws IOException, SQLException {
            return submit(collection, key, request, file.getFileName().toString(), () -> Files.newInputStream(file));
        }

        public PostgresIngestRequests.IngestResult submit(String collection, String key, String request,
                                                         String name, Source source) throws IOException, SQLException {
            require(collection, key, Action.JOB_SUBMIT);
            if (catalog() != null) {
                var jobs = catalog.collection(collection);
                var id = jobs.submit(key, request, name, source);
                boolean unchanged = JdbcCatalog.unchanged(jobs, request);
                return new PostgresIngestRequests.IngestResult(unchanged ? "UNCHANGED" : "ACCEPTED",
                        JdbcCatalog.sourceId(jobs, key), JdbcCatalog.generation(jobs, id), unchanged ? null : id);
            }
            var profile = collection(collection);
            String version = config.options().pipeline().version();
            Path root = config.directory().resolve("snapshots");
            var input = capture(root, name, source);
            var submission = new PostgresIngestRequests(db).accept(profile, key, request, root, input, version);
            if (!submission.retainedInputSnapshot()) {
                Files.deleteIfExists(input.path());
                Files.deleteIfExists(input.path().getParent());
            }
            return submission.result();
        }

        public PostgresIngestRequests.JobInfo getJob(UUID id) throws SQLException {
            if (catalog() != null) return catalog.info(id);
            checkJob(id, Action.JOB_STATUS);
            return new PostgresIngestRequests(database()).requireJob(config.namespace(), id);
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
            var backend = catalog();
            var result = DirectoryScan.run(db, backend == null ? collection(name) : backend.profile(name),
                    root, config.directory().resolve("snapshots"), DocIndexMain.MAX_INPUT_BYTES,
                    config.options().pipeline().version(), prune, backend == null ? null : backend.collection(name));
            return new ScanResult(result.scanId(), result.files(), result.pruned());
        }

        public GcResult gc(String name, int days, boolean apply) throws SQLException, IOException {
            if (session != null) throw new SecurityException("host only");
            if (days < 0) throw new IllegalArgumentException("invalid retention");
            if (catalog() != null) return JdbcScan.gc(catalog.collection(name), config.directory(), days, apply);
            var result = GenerationGc.run(db, config.directory(), collection(name).id(), days, apply);
            return new GcResult(result.applied(), result.candidates(), result.purged(), result.expiredCacheEntries());
        }

        public String cancel(UUID id) throws SQLException {
            if (catalog() != null) return catalog.job(id).cancel(id) ? "CANCELLED" : "UNCHANGED";
            checkJob(id, Action.JOB_CANCEL);
            return new PostgresIndexWork(database()).cancel(config.namespace(), id);
        }

        public PostgresIndexWork.Recovery retry(UUID id, String request, String actor) throws SQLException {
            if (catalog() != null) return catalog.retry(id, request, actor);
            checkJob(id, Action.JOB_RETRY);
            if (session != null) actor = session.principal().toString();
            return new PostgresIndexWork(database()).retry(config.namespace(), id, request, actor);
        }

        public PostgresIndexWork.Review review(UUID id, String hash, String actor, String request,
                                               boolean approve, String reason) throws SQLException {
            if (catalog() != null) return catalog.review(id, hash, actor, Objects.requireNonNull(request), approve, reason);
            checkJob(id, Action.JOB_REVIEW);
            if (session != null) actor = session.principal().toString();
            return new PostgresIndexWork(database()).decide(config.namespace(), id, hash, actor, request,
                    approve ? PostgresIndexWork.Decision.APPROVE : PostgresIndexWork.Decision.REJECT, reason);
        }

        public PostgresIngestRequests.Deletion delete(String collection, String key, String request) throws SQLException {
            require(collection, key, Action.JOB_DELETE);
            if (catalog() != null) {
                var jobs = catalog.collection(collection);
                var id = jobs.delete(key, request);
                return new PostgresIngestRequests.Deletion("DELETED", JdbcCatalog.sourceId(jobs, key),
                        JdbcCatalog.generation(jobs, id));
            }
            return new PostgresIngestRequests(database()).delete(collection(collection), key, request);
        }

        public List<SearchHit> search(String collection, String query, int limit)
                throws IOException, SQLException, InterruptedException {
            var policy = require(collection, "", Action.JOB_QUERY);
            if (catalog() != null) return catalog.search(collection, query, limit);
            return IndexCommands.search(database(), config.namespace(), collection, query, limit, binding, policy);
        }

        @Override public void close() {
            synchronized (subscriptions) {
                closed = true;
                subscriptions.forEach(ProgressSubscription::close);
                subscriptions.clear();
            }
        }
    }

    public static WorkerRuntime worker(Config config, DataSource db, HttpClient http) {
        return workerBound(config, db, JobEmbeddings.nativeClient(client(config, http)));
    }

    public static WorkerRuntime workerWithModel(Config config, DataSource db, EmbeddingModel model) {
        return workerBound(config, db, JobEmbeddings.fixed("custom", config.model(), model));
    }

    static WorkerRuntime workerBound(Config config, DataSource db, JobEmbeddings binding) {
        return new WorkerRuntime(config, db, binding, null);
    }

    /**
     * Borrows the host executor for index jobs. Dispatch, scheduler heartbeats and parser supervision
     * stay independent. Start explicitly and close the worker before shutting down host resources.
     * The executor must run accepted tasks or throw on rejection.
     */
    public static WorkerRuntime worker(Config config, DataSource db, HttpClient http, Executor executor) {
        return new WorkerRuntime(config, db, JobEmbeddings.nativeClient(client(config, http)),
                Objects.requireNonNull(executor, "executor"));
    }

    public static final class WorkerRuntime implements AutoCloseable {
        private final Config config;
        private final DataSource db;
        private final JobEmbeddings binding;
        private final Executor executor;
        private PostgresDispatch scheduler;
        private java.sql.Connection keeper;
        private Thread dispatcher;
        private volatile boolean stopped;
        private volatile String error;

        private WorkerRuntime(Config config, DataSource db, JobEmbeddings binding, Executor executor) {
            this.executor = executor;
            this.config = Objects.requireNonNull(config);
            this.db = Objects.requireNonNull(db);
            this.binding = Objects.requireNonNull(binding);
        }

        public synchronized void start() throws IOException {
            if (stopped || dispatcher != null) throw new IllegalStateException("Worker cannot be started twice");
            if (executor instanceof ExecutorService service && service.isShutdown()) {
                throw new IllegalStateException("Host executor already shut down");
            }
            try {
                if (JdbcCatalog.portable(db)) {
                    var catalog = new JdbcCatalog(db, config, binding);
                    // H2 AUTO_SERVER stops when its last connection closes. Do not borrow a pool slot.
                    if (db.getClass().getName().equals("org.h2.jdbcx.JdbcDataSource")) keeper = db.getConnection();
                    try {
                        dispatcher = Thread.ofVirtual().name("docindex-jdbc-worker").start(() -> dispatch(catalog));
                    } catch (RuntimeException | Error failure) {
                        closeKeeper();
                        throw failure;
                    }
                    return;
                }
            } catch (SQLException e) { throw new IOException("cannot select task backend", e); }
            startPostgres();
        }

        private void dispatch(JdbcCatalog catalog) {
            try {
                while (!stopped) {
                    try {
                        boolean ran;
                        if (executor == null) ran = catalog.dispatch();
                        else {
                            var task = new java.util.concurrent.FutureTask<Boolean>(catalog::dispatch);
                            try {
                                executor.execute(task);
                                ran = task.get();
                            } finally { task.cancel(true); }
                        }
                        error = null;
                        if (!ran) Thread.sleep(250);
                    } catch (SQLException | IOException | RuntimeException | java.util.concurrent.ExecutionException e) {
                        var cause = e instanceof java.util.concurrent.ExecutionException ? e.getCause() : e;
                        error = cause instanceof SQLException sql ? sql.getSQLState() : "JOB_FAILURE";
                        Thread.sleep(1000);
                    }
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }

        private void startPostgres() throws IOException {
            scheduler = new PostgresDispatch(config, db, binding, executor);
            dispatcher = Thread.ofVirtual().name("docindex-dispatch").start(this::dispatch);
        }

        private static final class PostgresDispatch {
            private final DbSchedulerWorker worker;

            PostgresDispatch(Config config, DataSource db, JobEmbeddings binding, Executor executor) throws IOException {
                var root = config.directory();
                var pipeline = config.options().pipeline();
                var processor = JobArtifacts.processor(root.resolve("snapshots"), root.resolve("attempts"), pipeline);
                var handler = new IndexJobProcessor(new PostgresIndexWork(db), processor, binding,
                        root, pipeline.version());
                DbSchedulerWorker.Handler jobs = handler::execute;
                worker = DbSchedulerWorker.start(db, executor == null ? jobs : new HostJobExecutor(executor, jobs));
            }

            boolean idle(String namespace) throws SQLException {
                return worker.dispatch(namespace) == PostgresOutbox.Outcome.IDLE;
            }

            void close() { worker.close(); }
        }

        private void dispatch() {
            try {
                while (!stopped) {
                    try {
                        boolean idle = scheduler.idle(config.namespace());
                        error = null;
                        if (idle) Thread.sleep(250);
                    } catch (SQLException failure) {
                        error = failure.getSQLState();
                        Thread.sleep(2000);
                    }
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }

        private void closeKeeper() {
            if (keeper != null) {
                try { keeper.close(); }
                catch (SQLException failure) { error = failure.getSQLState(); }
                keeper = null;
            }
        }

        public String lastDispatchSqlState() { return error; }

        @Override public synchronized void close() {
            if (stopped) return;
            stopped = true;
            if (dispatcher != null) dispatcher.interrupt();
            if (scheduler != null) scheduler.close();
            if (dispatcher != null && dispatcher != Thread.currentThread()) {
                try { dispatcher.join(10000); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            closeKeeper();
        }
    }
}
