module docindex.lucene {
    requires transitive docindex.task.jdbc;
    requires org.apache.lucene.core;
    requires static jdk.incubator.vector;
    exports dev.docindex.lucene;
    provides dev.docindex.app.jdbc.ProjectionProvider with dev.docindex.lucene.LuceneProvider;
}
