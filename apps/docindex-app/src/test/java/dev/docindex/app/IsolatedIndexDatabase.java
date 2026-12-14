package dev.docindex.app;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.postgresql.ds.PGSimpleDataSource;

import java.sql.SQLException;
import java.util.UUID;

/** A namespace scopes requests, but db-scheduler polls the entire queue table. */
final class IsolatedIndexDatabase implements BeforeAllCallback {
    private static final String DATABASE = "jdi_it_" + UUID.randomUUID().toString().replace("-", "");

    @Override
    public void beforeAll(ExtensionContext context) throws SQLException {
        String url = System.getenv("DOCINDEX_TEST_JDBC_URL");
        if (url == null || url.isBlank()) return;
        var store = context.getRoot().getStore(ExtensionContext.Namespace.create(IsolatedIndexDatabase.class));
        synchronized (IsolatedIndexDatabase.class) {
            if (store.get(DATABASE) != null) return;
            execute("CREATE DATABASE " + DATABASE);
            store.put(DATABASE, (ExtensionContext.Store.CloseableResource) () -> execute("DROP DATABASE " + DATABASE));
        }
    }

    static PGSimpleDataSource dataSource() {
        var source = PostgresIngestIT.adminDatabase();
        source.setDatabaseName(DATABASE);
        return source;
    }

    private static void execute(String sql) throws SQLException {
        try (var connection = PostgresIngestIT.adminDatabase().getConnection();
             var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
