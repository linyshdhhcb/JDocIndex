package dev.docindex.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.List;
import java.util.Map;

/** Independent evidence for original PDF pages without content streams or annotations. */
public interface PdfBlankPageVerifier {
    String version();

    @FunctionalInterface
    interface PageReader { void read(int page, Path raster) throws IOException; }

    /** Return false without invoking the reader if rasterization is unavailable. */
    default boolean renderPages(Path source, int count, List<Integer> pages, Path directory, PageReader reader)
            throws IOException { return false; }

    /**
     * Page number to column hints. Positive entries give one UTF-16 space offset per nonblank line.
     * A negative first entry encodes [-columnCount, firstNonblankRow, rowCount, ...spaceOffsets].
     * Row indices are zero-based. The band has two or three columns, with offsets in row-major order.
     */
    default Map<Integer, List<Integer>> columnBreaks(Path snapshot, String markdown, PdfPageCoverage pages)
            throws IOException {
        return Map.of();
    }

    Set<Integer> confirmedBlankPages(Path snapshot, int expectedPages) throws IOException;
}
