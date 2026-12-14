module docindex.pdf.evidence {
    requires docindex.api;
    requires java.desktop;
    requires org.apache.pdfbox;
    exports dev.docindex.pdf;
    provides dev.docindex.api.PdfBlankPageVerifier with dev.docindex.pdf.PdfBoxBlankPageVerifier;
}
