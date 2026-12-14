module jdocindex.sdk {
    requires transitive docindex.task.sdk;
    requires transitive docindex.rag.adapters;
    requires docindex.parser.xberg;
    exports dev.docindex.sdk;
}
