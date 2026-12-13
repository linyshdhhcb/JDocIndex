module docindex.lucene {
    requires transitive docindex.task.jdbc;
    requires org.apache.lucene.core;
    exports dev.docindex.lucene;
}
