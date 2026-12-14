module docindex.server {
    requires transitive docindex.task.sdk;
    requires jdk.httpserver;
    requires com.fasterxml.jackson.databind;
    opens dev.docindex.server to com.fasterxml.jackson.databind;
    exports dev.docindex.server;
}
