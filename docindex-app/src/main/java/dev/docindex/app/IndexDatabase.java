package dev.docindex.app;

import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;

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
}
