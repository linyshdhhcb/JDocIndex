package dev.docindex.app;

import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.sql.SQLException;

final class IndexDatabase {
    private IndexDatabase() {
    }

    static PGSimpleDataSource openDataSource() {
        String password = System.getenv("DOCINDEX_JDBC_PASSWORD");
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("DOCINDEX_JDBC_PASSWORD is required for database commands");
        }
        var source = new PGSimpleDataSource();
        source.setUrl(System.getenv().getOrDefault("DOCINDEX_JDBC_URL",
                "jdbc:postgresql://127.0.0.1:15432/docindex"));
        source.setUser(System.getenv().getOrDefault("DOCINDEX_JDBC_USER", "docindex"));
        source.setPassword(password);
        source.setConnectTimeout(5);
        return source;
    }

    static int migrate() {
        return migrate(openDataSource());
    }

    static int migrate(DataSource dataSource) {
        return Flyway.configure()
                .dataSource(dataSource)
                .defaultSchema("docindex")
                .locations("classpath:db/migration")
                .cleanDisabled(true)
                .load()
                .migrate().migrationsExecuted;
    }

    static Health inspect() throws SQLException {
        var source = openDataSource();
        source.setSocketTimeout(5);
        try (var connection = source.getConnection();
             var statement = connection.prepareStatement("""
                     SELECT current_setting('server_version'), current_setting('server_version_num')::integer,
                            (SELECT extversion FROM pg_extension WHERE extname = 'vector'),
                            EXISTS (SELECT 1 FROM information_schema.columns
                                    WHERE table_schema = 'docindex' AND table_name = 'di_review' AND column_name = 'decision')
                              AND to_regclass('docindex.di_checkpoint') IS NOT NULL
                              AND to_regclass('docindex.di_artifact') IS NOT NULL
                              AND to_regclass('docindex.di_scan') IS NOT NULL
                              AND to_regclass('docindex.di_embedding_cache') IS NOT NULL
                              AND to_regclass('docindex.di_recovery') IS NOT NULL
                              AND to_regclass('docindex.di_chunk') IS NOT NULL
                              AND to_regclass('docindex_queue.scheduled_tasks') IS NOT NULL
                     """);
             var rows = statement.executeQuery()) {
            if (!rows.next()) {
                throw new SQLException("Database did not return its version");
            }
            int version = rows.getInt(2);
            String vector = rows.getString(3);
            boolean migrated = rows.getBoolean(4);
            return new Health(version >= 170000 && version < 180000 && "0.8.7".equals(vector) && migrated,
                    rows.getString(1), vector, migrated, null);
        }
    }

    record Health(boolean ready, String version, String pgvector, boolean migrated, String error) {
    }
}
