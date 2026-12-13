package dev.docindex.app;

import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.sql.SQLException;

final class IndexDatabase {
    private IndexDatabase() {
    }

    static boolean h2() { return System.getenv().getOrDefault("DOCINDEX_JDBC_URL", "").startsWith("jdbc:h2:"); }

    static DataSource tasks() {
        if (!h2()) {
            var source = openDataSource();
            source.setSocketTimeout(30);
            return source;
        }
        String password = System.getenv("DOCINDEX_JDBC_PASSWORD");
        if (password == null || password.isBlank()) throw new IllegalArgumentException("DOCINDEX_JDBC_PASSWORD required");
        try {
            var type = Class.forName("org.h2.jdbcx.JdbcDataSource");
            var source = type.getConstructor().newInstance();
            type.getMethod("setURL", String.class).invoke(source, System.getenv("DOCINDEX_JDBC_URL"));
            type.getMethod("setUser", String.class).invoke(source, System.getenv().getOrDefault("DOCINDEX_JDBC_USER","docindex"));
            type.getMethod("setPassword", String.class).invoke(source, password);
            return (DataSource) source;
        } catch (ReflectiveOperationException e) { throw new IllegalArgumentException("H2 JDBC driver required", e); }
    }

    static PGSimpleDataSource openDataSource() {
        if (h2()) throw new IllegalArgumentException("PostgreSQL operation unavailable on H2");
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
        try { return JDocIndex.migrate(tasks()); }
        catch (RuntimeException e) { throw new IllegalArgumentException("database migration failed", e); }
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
        if (h2()) {
            try (var c = tasks().getConnection(); var s = c.createStatement()) {
                s.executeQuery("SELECT scope_id FROM jdi_catalog_v1 WHERE 1=0").close();
                return new Health(true, "H2 " + c.getMetaData().getDatabaseProductVersion(), null, true, null);
            }
        }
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
