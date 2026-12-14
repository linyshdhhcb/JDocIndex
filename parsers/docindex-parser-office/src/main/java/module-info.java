module docindex.parser.office {
    requires docindex.api;
    requires org.apache.poi.poi;
    requires org.apache.poi.ooxml;
    exports dev.docindex.parser.office;
    provides dev.docindex.api.WorkbookEvidenceReader with dev.docindex.parser.office.PoiWorkbookEvidenceReader;
}
