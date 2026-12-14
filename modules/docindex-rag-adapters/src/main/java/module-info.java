module docindex.rag.adapters {
    requires transitive docindex.http.json;
    requires transitive docindex.rag;
    requires transitive java.net.http;
    requires transitive java.sql;
    requires java.naming;
    requires jdk.httpserver;
    requires com.fasterxml.jackson.databind;
    exports dev.docindex.rag.adapters;
    opens dev.docindex.rag.adapters to com.fasterxml.jackson.databind;
}
