module docindex.task.sdk {
    requires docindex.embedding.openai;
    requires transitive docindex.task.jdbc;
    requires transitive java.net.http;
    requires jdk.httpserver;
    requires com.fasterxml.jackson.databind;
    exports dev.docindex.app;
    opens dev.docindex.app to com.fasterxml.jackson.databind;
    uses dev.docindex.app.DatabaseExtension;
}
