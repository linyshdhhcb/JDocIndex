package dev.docindex.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Optional workbook evidence provider for the same immutable snapshot used by the main parser. */
public interface WorkbookEvidenceReader {
    String version();

    List<XlsxSheet> enrich(Path snapshot, String markdown, List<XlsxSheet> sheets) throws IOException;
}
