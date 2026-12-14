module docindex.task.sdk {
    requires transitive docindex.task.jdbc;
    requires transitive java.net.http;
    requires com.fasterxml.jackson.databind;
    requires transitive docindex.embedding.ollama;
    requires docindex.parser.xberg;
    exports dev.docindex.app;
    opens dev.docindex.app to com.fasterxml.jackson.databind;
    uses dev.docindex.app.DatabaseExtension;
}
