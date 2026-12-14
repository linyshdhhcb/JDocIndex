module docindex.embedding.ollama {
    requires transitive docindex.rag;
    requires transitive java.net.http;
    requires com.fasterxml.jackson.databind;
    exports dev.docindex.embedding.ollama;
    opens dev.docindex.embedding.ollama to com.fasterxml.jackson.databind;
}
