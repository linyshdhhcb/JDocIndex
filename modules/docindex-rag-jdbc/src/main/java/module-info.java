module docindex.rag.jdbc {
    requires transitive docindex.rag;
    requires transitive java.sql;
    requires java.naming;
    requires com.fasterxml.jackson.databind;
    opens dev.docindex.rag.jdbc to com.fasterxml.jackson.databind;
    exports dev.docindex.rag.jdbc;
    exports dev.docindex.rag.jdbc.internal to docindex.task.jdbc;
}
