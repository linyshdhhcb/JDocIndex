module docindex.embedding.openai {
    requires transitive docindex.rag;
    requires transitive docindex.http.json;
    exports dev.docindex.embedding.openai;
}
