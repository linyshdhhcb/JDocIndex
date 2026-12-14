module docindex.app {
    requires docindex.embedding.ollama;
    requires docindex.cli;
    requires docindex.server;
    requires docindex.vector.pgvector;
    requires transitive docindex.task.sdk;
    requires docindex.store.postgres;
    requires docindex.job.dbscheduler;
    requires com.fasterxml.jackson.databind;
    requires org.postgresql.jdbc;
    requires flyway.core;
    // Flyway reads SQL through ClassLoader.getResourceAsStream.
    opens db.migration;
    opens dev.docindex.app.pg to com.fasterxml.jackson.databind;
    provides dev.docindex.app.DatabaseExtension with dev.docindex.app.pg.PostgresDatabase;
    provides dev.docindex.app.jdbc.TaskBackend with dev.docindex.app.pg.PostgresTasks;
}
