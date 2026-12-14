package dev.docindex.app.jdbc;

import dev.docindex.rag.jdbc.JdbcRagKeys;
import javax.sql.DataSource;
import java.sql.SQLException;

public final class H2Tasks implements TaskBackend {
    @Override public boolean supports(String product) { return "H2".equals(product); }

    @Override public JdbcCatalog open(DataSource db, Context context) {
        var catalog = new JdbcCatalog(db, context.settings(), context.embeddings());
        catalog.restrict(context.session());
        return catalog;
    }

    @Override public Dispatcher start(DataSource db, TaskSettings settings, JobEmbeddings binding,
                                       java.util.concurrent.Executor executor, int parallelism) throws SQLException {
        var catalog = open(db, new Context(settings, binding, null));
        // Keep AUTO_SERVER alive without consuming a pool slot.
        var keeper = db.getClass().getName().equals("org.h2.jdbcx.JdbcDataSource") ? db.getConnection() : null;
        return new Dispatcher() {
            public int dispatchThreads() { return parallelism; }
            public boolean dispatch() throws SQLException, java.io.IOException, InterruptedException {
                if (executor == null) return catalog.dispatch();
                var task = new java.util.concurrent.FutureTask<Boolean>(catalog::dispatch);
                try {
                    executor.execute(task);
                    return task.get();
                } catch (java.util.concurrent.ExecutionException failure) {
                    if (failure.getCause() instanceof SQLException sql) throw sql;
                    throw new java.io.IOException("worker failed", failure.getCause());
                } finally {
                    task.cancel(true);
                }
            }

            public void close() throws SQLException { if (keeper != null) keeper.close(); }
        };
    }

    @Override public int migrate(DataSource db) throws SQLException {
        boolean installed;
        try (var c = db.getConnection(); var r = c.getMetaData().getTables(null, c.getSchema(), "%", null)) {
            installed = false;
            while (r.next()) if ("jdi_catalog_v1".equalsIgnoreCase(r.getString("TABLE_NAME"))) installed = true;
        }
        JdbcJobs.install(db);
        JdbcRagKeys.install(db);
        return installed ? 0 : 1;
    }
}
