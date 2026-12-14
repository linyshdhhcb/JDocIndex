module docindex.cli {
    requires transitive docindex.task.sdk;
    requires docindex.server;
    requires docindex.worker;
    requires docindex.embedding.openai;
    requires com.fasterxml.jackson.databind;
    opens dev.docindex.cli to com.fasterxml.jackson.databind;
    exports dev.docindex.cli;
}
