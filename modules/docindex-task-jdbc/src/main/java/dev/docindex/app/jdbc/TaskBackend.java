package dev.docindex.app.jdbc;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.task.TaskProvider;
import dev.docindex.task.TaskStore;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.Executor;
import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Objects;

public interface TaskBackend extends TaskProvider<TaskBackend.Context, TaskBackend.Managed> {
    record Scan(UUID scanId, int files, int pruned) {}
    record Gc(boolean applied, int candidates, int purged, int expiredCacheEntries) {}

    interface Managed extends TaskStore {
        default String collectionOf(UUID id) throws SQLException { return info(id).collection(); }
        JdbcRagKeys keys(String name) throws SQLException;
        Scan scan(java.nio.file.Path root, String name, boolean prune) throws SQLException, IOException;
        Gc gc(String name, int days, boolean apply) throws SQLException, IOException;
    }

    /** Optional candidate retrieval. Always recheck current grants and active jobs in the store. */
    interface Advanced extends Managed {
        java.util.List<TaskSearch.Result> advanced(String collection, String query, TaskSearch.Options options,
                dev.docindex.rag.Retrieval.Reranker reranker) throws SQLException, IOException, InterruptedException;
    }

    interface Projected extends Managed {
        java.util.List<SearchHit> search(String name, String query, int limit,
                                         JdbcRagIndex.Projection projection)
                throws SQLException, IOException, InterruptedException;
    }

    interface Dispatcher extends AutoCloseable {
        /** Only return more than one if dispatch can safely run concurrently. */
        default int dispatchThreads() { return 1; }
        boolean dispatch() throws SQLException, IOException, InterruptedException;
        @Override void close() throws SQLException;
    }

    Dispatcher start(DataSource db, TaskSettings settings, JobEmbeddings binding, Executor executor, int parallelism)
            throws IOException, SQLException;

    record Context(TaskSettings settings, JobEmbeddings embeddings, JdbcRagKeys.Session session) {
        public Context {
            Objects.requireNonNull(settings);
            Objects.requireNonNull(embeddings);
        }
    }

    static TaskBackend resolve(DataSource db) throws SQLException {
        return TaskProvider.resolve(TaskBackend.class, db);
    }
}
