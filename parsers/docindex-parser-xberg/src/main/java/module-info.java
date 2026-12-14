module docindex.parser.xberg {
    requires transitive docindex.api;
    requires java.xml;
    requires xberg;
    requires com.fasterxml.jackson.databind;
    requires com.fasterxml.jackson.datatype.jdk8;
    exports dev.docindex.parser.xberg;
    opens dev.docindex.parser.xberg to com.fasterxml.jackson.databind;
    uses dev.docindex.api.PdfBlankPageVerifier;
}
