package dev.docindex.app;

import dev.docindex.task.TaskStore;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresIndexWork;
import dev.docindex.store.postgres.PostgresIngestRequests;
import dev.docindex.rag.adapters.JdbcRagIndex.Action;
import dev.docindex.rag.adapters.JdbcRagKeys;
import javax.sql.DataSource;
import java.sql.SQLException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

public final class PostgresTasks implements TaskBackend {
    @Override public boolean supports(String product) { return "PostgreSQL".equals(product); }
    @Override public int migrate(DataSource db) { return IndexDatabase.migrate(db); }
    @Override public TaskStore open(DataSource db, Context context) { return new Store(db, context); }

    private record Store(DataSource db, Context context) implements TaskStore {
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
            var job = new PostgresIngestRequests(db).requireJob(namespace(), id);
            require(job.collection(), job.sourceKey(), action);
            return LegacyTypes.task(job);
        }

        private String actor(String supplied) {
            return context.session() == null ? supplied : context.session().principal().toString();
        }

        @Override public CollectionProfile create(String name) throws SQLException, IOException, InterruptedException {
            if (context.session() != null) throw new SecurityException("host only");
            var client = context.embeddings();
            var model = client.probe(context.settings().model());
            return LegacyTypes.task(new PostgresCollections(db).create(namespace(), name, model.modelId(),
                    model.digest(), model.dimensions(), client.contextLength(model), client.provider()));
        }

        @Override public IngestResult submit(String collection, String key, String request, String name, Source source)
                throws IOException, SQLException {
            require(collection, key, Action.JOB_SUBMIT);
            var profile = profile(collection);
            var version = TaskSettings.pipeline(context.settings().options()).version();
            var root = context.settings().directory().resolve("snapshots");
            var input = JobArtifacts.capture(root, name, source);
            var submission = new PostgresIngestRequests(db).accept(profile, key, request, root, input, version);
            if (!submission.retainedInputSnapshot()) {
                Files.deleteIfExists(input.path());
                Files.deleteIfExists(input.path().getParent());
            }
            return LegacyTypes.task(submission.result());
        }

        @Override public JobInfo info(UUID id) throws SQLException { return check(id, Action.JOB_STATUS); }
        @Override public String cancel(UUID id) throws SQLException {
            check(id, Action.JOB_CANCEL);
            return new PostgresIndexWork(db).cancel(namespace(), id);
        }

        @Override public Recovery retry(UUID id, String request, String actor) throws SQLException {
            check(id, Action.JOB_RETRY);
            return LegacyTypes.task(new PostgresIndexWork(db).retry(namespace(), id, request, actor(actor)));
        }

        @Override public Review review(UUID id, String hash, String actor, String request, boolean approve, String reason)
                throws SQLException {
            check(id, Action.JOB_REVIEW);
            var work = new PostgresIndexWork(db);
            if (request == null) return LegacyTypes.task(work.review(namespace(), id));
            return LegacyTypes.task(work.decide(namespace(), id, hash, actor(actor), request,
                    approve ? PostgresIndexWork.Decision.APPROVE : PostgresIndexWork.Decision.REJECT, reason));
        }

        @Override public Deletion delete(String collection, String key, String request) throws SQLException {
            require(collection, key, Action.JOB_DELETE);
            return LegacyTypes.task(new PostgresIngestRequests(db).delete(profile(collection), key, request));
        }

        @Override public List<SearchHit> search(String name, String query, int limit)
                throws SQLException, IOException, InterruptedException {
            var policy = require(name, "", Action.JOB_QUERY);
            return IndexCommands.search(db, namespace(), name, query, limit, context.embeddings(), policy)
                    .stream().map(LegacyTypes::task).toList();
        }
    }
}
