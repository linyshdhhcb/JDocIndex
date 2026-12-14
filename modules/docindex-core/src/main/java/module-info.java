module docindex.core {
    requires transitive docindex.api;
    requires org.commonmark;
    requires com.fasterxml.jackson.databind;
    exports dev.docindex.core.chunk;
    opens dev.docindex.core.chunk to com.fasterxml.jackson.databind;
    exports dev.docindex.core.clean;
    opens dev.docindex.core.clean to com.fasterxml.jackson.databind;
    exports dev.docindex.core.parser;
    opens dev.docindex.core.parser to com.fasterxml.jackson.databind;
    exports dev.docindex.core.snapshot;
    opens dev.docindex.core.snapshot to com.fasterxml.jackson.databind;
    uses dev.docindex.api.PdfBlankPageVerifier;
}
