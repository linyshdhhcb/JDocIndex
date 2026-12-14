package dev.docindex.app.pg;

import dev.docindex.app.*;
import dev.docindex.app.jdbc.*;

import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.sql.SQLException;

import java.io.IOException;
import java.nio.file.Path;
import dev.docindex.app.IndexDatabase.Health;

public final class PostgresDatabase implements DatabaseExtension {
    @Override public DataSource source(String url, String user, String password) {
        var source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(user);
        source.setPassword(password);
        source.setConnectTimeout(5);
        return source;
    }

    @Override public DataSource configured() {
        var source = openDataSource();
        source.setSocketTimeout(30);
        return source;
    }

    @Override public int importData(DataSource source, Path root, DataSource target, JDocIndex.Config config,
                                    JobEmbeddings embeddings, String name) throws IOException, SQLException {
        return PostgresMigration.run(source, root, target, config, embeddings, name);
    }

    @Override public int syncH2(DataSource source, Path root, DataSource target, JDocIndex.Config config, String name)
            throws IOException, SQLException {
        return H2Cutover.run(source, root, target, config, name);
    }

    @Override public ArchiveFiles.Report archive(Path data, Path archive, boolean restore)
            throws SQLException, IOException, InterruptedException {
        var db = openDataSource();
        Path bin = Path.of(System.getenv().getOrDefault("DOCINDEX_PG_BIN", ""));
        return restore ? IndexBackup.restore(db, data, archive, bin) : IndexBackup.backup(db, data, archive, bin);
    }

    static PGSimpleDataSource openDataSource() {
        if (IndexDatabase.h2()) throw new IllegalArgumentException("PostgreSQL operation unavailable on H2");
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

    static int migrate(DataSource dataSource) {
        return Flyway.configure()
                .dataSource(dataSource)
                .defaultSchema("docindex")
                .locations("classpath:db/migration")
                .cleanDisabled(true)
                .load()
                .migrate().migrationsExecuted;
    }

    @Override public Health inspect() throws SQLException {
        var source = openDataSource();
        return inspect(source);
    }

    public static Health inspect(PGSimpleDataSource source) throws SQLException {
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
                              AND to_regclass('docindex.di_chunk_payload') IS NOT NULL
                              AND to_regclass('docindex.di_publication_delta') IS NOT NULL
                              AND to_regclass('docindex.di_replica_head') IS NOT NULL
                              AND to_regclass('docindex_queue.scheduled_tasks') IS NOT NULL
                              AND has_table_privilege(to_regclass('jdi_grant_v1'), 'SELECT')
                              AND has_table_privilege(to_regclass('jdi_budget_v1'), 'SELECT')
                              AND has_table_privilege(to_regclass('jdi_budget_v1'), 'INSERT')
                              AND has_table_privilege(to_regclass('jdi_budget_v1'), 'UPDATE')
                              AND has_table_privilege(to_regclass('jdi_permit_v1'), 'SELECT')
                              AND has_table_privilege(to_regclass('jdi_permit_v1'), 'INSERT')
                              AND has_table_privilege(to_regclass('jdi_permit_v1'), 'UPDATE')
                              AND has_table_privilege(to_regclass('jdi_permit_v1'), 'DELETE')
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
}
