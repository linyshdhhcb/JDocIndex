module docindex.task.jdbc {
    requires transitive docindex.task.api;
    requires transitive docindex.rag;
    requires transitive docindex.rag.jdbc;
    requires transitive docindex.core;
    requires com.fasterxml.jackson.databind;
    exports dev.docindex.app.jdbc;
    exports dev.docindex.app.internal to docindex.app;
    opens dev.docindex.app.jdbc to com.fasterxml.jackson.databind;
    uses dev.docindex.app.jdbc.ParserWorkerLauncher;
    uses dev.docindex.api.WorkbookEvidenceReader;
    uses dev.docindex.api.PdfBlankPageVerifier;
    provides dev.docindex.app.jdbc.TaskBackend with dev.docindex.app.jdbc.H2Tasks;
}
