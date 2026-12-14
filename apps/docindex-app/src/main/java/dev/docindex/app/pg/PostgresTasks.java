package dev.docindex.app.pg;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.app.*;
import dev.docindex.app.jdbc.*;

import dev.docindex.job.dbscheduler.DbSchedulerWorker;
import dev.docindex.store.postgres.PostgresOutbox;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresEmbeddingCache;
import dev.docindex.store.postgres.PostgresIndexWork;
import dev.docindex.store.postgres.PostgresIngestRequests;
import dev.docindex.rag.jdbc.JdbcRagIndex.Action;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import javax.sql.DataSource;
import java.sql.SQLException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

public final class PostgresTasks implements TaskBackend {
    static List<PostgresCollections.SearchHit> search(javax.sql.DataSource db, String namespace, String collection,
            String query, int limit, JobEmbeddings client, JdbcRagKeys.Policy policy)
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
        var model = client.bind(PostgresMapping.task(profile));
        if (cached == null) {
            var response = client.embedMeasured(model, List.of(input));
            vector = response.vectors().getFirst();
            cache.rememberQuery(profile, hash, new PostgresEmbeddingCache.Value(vector, response.actualTokens()));
        } else {
            client.verifyProfile(model);
            vector = cached.vector();
        }
        if (policy == null) return collections.search(profile, vector, limit);
        var search = JdbcRagIndex.Action.JOB_SEARCH;
        boolean allowed = policy.defaults().contains(search);
        var exceptions = policy.overrides().entrySet().stream()
                .filter(e -> e.getValue().contains(search) != allowed).map(java.util.Map.Entry::getKey).toList();
        return collections.search(profile, vector, limit, allowed, exceptions);
    }

    @Override public boolean supports(String product) { return "PostgreSQL".equals(product); }
    @Override public int migrate(DataSource db) throws SQLException {
        int applied = PostgresDatabase.migrate(db);
        JdbcRagKeys.install(db);
        return applied;
    }
    @Override public Managed open(DataSource db, Context context) { return new Store(db, context); }

    @Override public Dispatcher start(DataSource db, TaskSettings settings, JobEmbeddings binding,
                                       java.util.concurrent.Executor executor, int parallelism) throws IOException {
        var root = settings.directory();
        var pipeline = TaskSettings.pipeline(settings.options());
        var processor = JobArtifacts.processor(root.resolve("snapshots"), root.resolve("attempts"), pipeline);
        var handler = new IndexJobProcessor(new PostgresIndexWork(db), processor, binding, root, pipeline.version());
        DbSchedulerWorker.Handler jobs = handler::execute;
        var worker = DbSchedulerWorker.start(db, executor == null ? jobs : new HostJobExecutor(executor, jobs), parallelism);
        return new Dispatcher() {
            public boolean dispatch() throws SQLException {
                return worker.dispatch(settings.namespace()) != PostgresOutbox.Outcome.IDLE;
            }
            public void close() { worker.close(); }
        };
    }

    private record Store(DataSource db, Context context) implements Managed, TaskBackend.Advanced {
        private void host() {
            if (context.session() != null) throw new SecurityException("host only");
        }

        @Override public JdbcRagKeys keys(String name) throws SQLException {
            host();
            var p = profile(name);
            var binding = context.embeddings();
            if (!p.usesProvider(binding.provider())) throw new IllegalArgumentException("provider mismatch");
            return new JdbcRagKeys(db, binding.portable(new JobEmbeddings.Profile(
                    p.modelId(), p.modelDigest(), p.dimensions())));
        }

        @Override public Scan scan(java.nio.file.Path root, String name, boolean prune) throws SQLException, IOException {
            host();
            return DirectoryScan.run(db, profile(name), root, context.settings().directory().resolve("snapshots"),
                    JobArtifacts.maxInputBytes(), TaskSettings.pipeline(context.settings().options()).version(), prune);
        }

        @Override public Gc gc(String name, int days, boolean apply) throws SQLException, IOException {
            host();
            if (days < 0) throw new IllegalArgumentException("invalid retention");
            var result = GenerationGc.run(db, context.settings().directory(), profile(name).id(), days, apply);
            return new Gc(result.applied(), result.candidates(), result.purged(), result.expiredCacheEntries());
        }

        private String namespace() { return context.settings().namespace(); }

        private PostgresCollections.CollectionProfile profile(String name) throws SQLException {
            return new PostgresCollections(db).require(namespace(), name);
        }

        private JdbcRagKeys.Policy require(String name, String source, Action action) throws SQLException {
            if (context.session() == null) return null;
            try (var c = db.getConnection()) {
                var policy = context.session().verify(c, namespace(), name);
                if (!policy.permits(source, action)) throw new SecurityException("operation denied");
                return policy;
            }
        }

        private JobInfo check(UUID id, Action action) throws SQLException {
            var job = new PostgresIngestRequests(db, dev.docindex.app.jdbc.RequestLease::beforeCommit).requireJob(namespace(), id);
            require(job.collection(), job.sourceKey(), action);
            return PostgresMapping.task(job);
        }

        private String actor(String supplied) {
            return context.session() == null ? supplied : context.session().principal().toString();
        }

        @Override public CollectionProfile create(String name) throws SQLException, IOException, InterruptedException {
            if (context.session() != null) throw new SecurityException("host only");
            var client = context.embeddings();
            var model = client.probe(context.settings().model());
            return PostgresMapping.task(new PostgresCollections(db).create(namespace(), name, model.modelId(),
                    model.digest(), model.dimensions(), client.contextLength(model), client.provider()));
        }

        @Override public IngestResult submit(String collection, String key, String request, String name, Source source)
                throws IOException, SQLException {
            require(collection, key, Action.JOB_SUBMIT);
            var profile = profile(collection);
            var version = TaskSettings.pipeline(context.settings().options()).version();
            var root = context.settings().directory().resolve("snapshots");
            var input = JobArtifacts.capture(root, name, source);
            var submission = new PostgresIngestRequests(db, dev.docindex.app.jdbc.RequestLease::beforeCommit).accept(profile, key, request, root, input, version);
            if (!submission.retainedInputSnapshot()) {
                Files.deleteIfExists(input.path());
                Files.deleteIfExists(input.path().getParent());
            }
            return PostgresMapping.task(submission.result());
        }

        @Override public String collectionOf(UUID id) throws SQLException {
            host();
            try (var c = db.getConnection(); var s = c.prepareStatement("""
                    SELECT c.name FROM docindex.di_job j
                    JOIN docindex.di_source src ON src.id=j.source_id
                    JOIN docindex.di_collection c ON c.id=src.collection_id
                    WHERE c.namespace=? AND j.id=?
                    """)) {
                s.setString(1, namespace());
                s.setObject(2, id);
                try (var rows = s.executeQuery()) {
                    if (!rows.next()) throw new IllegalArgumentException("Job does not exist in this namespace");
                    return rows.getString(1);
                }
            }
        }

        @Override public JobInfo info(UUID id) throws SQLException { return check(id, Action.JOB_STATUS); }
        @Override public String cancel(UUID id) throws SQLException {
            check(id, Action.JOB_CANCEL);
            return new PostgresIndexWork(db, dev.docindex.app.jdbc.RequestLease::beforeCommit).cancel(namespace(), id);
        }

        @Override public Recovery retry(UUID id, String request, String actor) throws SQLException {
            check(id, Action.JOB_RETRY);
            return PostgresMapping.task(new PostgresIndexWork(db, dev.docindex.app.jdbc.RequestLease::beforeCommit).retry(namespace(), id, request, actor(actor)));
        }

        @Override public java.util.Optional<Review> decision(UUID id) throws SQLException {
            check(id, Action.JOB_REVIEW);
            return java.util.Optional.of(PostgresMapping.task(new PostgresIndexWork(db, dev.docindex.app.jdbc.RequestLease::beforeCommit).review(namespace(), id)));
        }

        @Override public Review review(UUID id, String hash, String actor, String request, boolean approve, String reason)
                throws SQLException {
            check(id, Action.JOB_REVIEW);
            var work = new PostgresIndexWork(db, dev.docindex.app.jdbc.RequestLease::beforeCommit);
            java.util.Objects.requireNonNull(request, "request");
            return PostgresMapping.task(work.decide(namespace(), id, hash, actor(actor), request,
                    approve ? PostgresIndexWork.Decision.APPROVE : PostgresIndexWork.Decision.REJECT, reason));
        }

        @Override public Deletion delete(String collection, String key, String request) throws SQLException {
            require(collection, key, Action.JOB_DELETE);
            return PostgresMapping.task(new PostgresIngestRequests(db, dev.docindex.app.jdbc.RequestLease::beforeCommit).delete(profile(collection), key, request));
        }

        @Override public List<TaskSearch.Result> advanced(String name, String query, TaskSearch.Options options,
                dev.docindex.rag.Retrieval.Reranker reranker) throws SQLException, IOException, InterruptedException {
            var snapshot = new TaskSearch.Snapshot(require(name, "", Action.JOB_QUERY));
            var p = profile(name);
            var binding = context.embeddings();
            var model = binding.portable(binding.bind(PostgresMapping.task(p)));
            try (var c = db.getConnection()) {
                c.setAutoCommit(false);
                try (var s = c.prepareStatement("""
                        SELECT k.id, s.source_key, k.generation, k.ordinal, k.content, k.provenance::text, k.embedding::text
                        FROM docindex.di_chunk k JOIN docindex.di_source s ON s.id=k.source_id
                        AND s.collection_id=k.collection_id WHERE k.collection_id=? AND k.profile_hash=?
                        AND k.dimensions=? AND s.deleted_at IS NULL AND s.active_generation=k.generation
                        """ + options.filter().condition(true) + " ORDER BY s.source_key,k.ordinal")) {
                    options.filter().bind(s, 4);
                    s.setQueryTimeout(30);
                    s.setFetchSize(64);
                    s.setObject(1, p.id());
                    s.setString(2, p.profileHash());
                    s.setInt(3, p.dimensions());
                    try (var rows = s.executeQuery()) {
                        while (rows.next()) {
                            if (!snapshot.allows(rows.getString(2))) continue;
                            String data = rows.getString(7);
                            List<Float> vector = options.vector() == 0 ? List.of() : java.util.Arrays.stream(
                                    data.substring(1, data.length()-1).split(",")).map(Float::valueOf).toList();
                            snapshot.add(new TaskSearch.Chunk(rows.getString(1), rows.getString(2), rows.getLong(3),
                                    rows.getInt(4), rows.getString(5), rows.getString(6)), vector);
                        }
                    }
                }
                c.commit();
            }
            return snapshot.rank(query, options, model, reranker);
        }

        @Override public List<SearchHit> search(String name, String query, int limit)
                throws SQLException, IOException, InterruptedException {
            var policy = require(name, "", Action.JOB_QUERY);
            return PostgresTasks.search(db, namespace(), name, query, limit, context.embeddings(), policy)
                    .stream().map(PostgresMapping::task).toList();
        }
    }
}
