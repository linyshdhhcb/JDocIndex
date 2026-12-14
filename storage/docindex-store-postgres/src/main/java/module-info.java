module docindex.store.postgres {
    requires transitive docindex.api;
    requires transitive java.sql;
    requires pgvector;
    requires org.postgresql.jdbc;
    exports dev.docindex.store.postgres;
}
