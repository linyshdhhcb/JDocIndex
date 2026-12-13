package dev.docindex.app;

import dev.docindex.task.TaskProvider;
import dev.docindex.task.TaskStore;
import dev.docindex.rag.adapters.JdbcRagKeys;
import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Objects;

public interface TaskBackend extends TaskProvider<TaskBackend.Context, TaskStore> {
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
