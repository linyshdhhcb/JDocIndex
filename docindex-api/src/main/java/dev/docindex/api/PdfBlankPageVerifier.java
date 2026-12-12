package dev.docindex.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.List;
import java.util.Map;

/** Independent evidence for original PDF pages without content streams or annotations. */
public interface PdfBlankPageVerifier {
    String version();

    /** Page number to zero-based separating space in each nonblank Markdown line. */
    default Map<Integer, List<Integer>> columnBreaks(Path snapshot, String markdown, PdfPageCoverage pages)
            throws IOException {
        return Map.of();
    }

    Set<Integer> confirmedBlankPages(Path snapshot, int expectedPages) throws IOException;
}
