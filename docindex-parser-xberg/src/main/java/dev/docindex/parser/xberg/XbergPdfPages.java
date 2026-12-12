package dev.docindex.parser.xberg;

import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PdfPageCoverage.MarkdownRange;
import dev.docindex.api.PdfPageCoverage.Page;
import dev.docindex.api.PdfPageCoverage.State;
import io.xberg.ExtractedDocument;
import io.xberg.PageBoundary;
import io.xberg.PageContent;
import io.xberg.PageUnitType;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;

final class XbergPdfPages {
    private XbergPdfPages() {
    }

    private static boolean isPdf(ExtractedDocument document) {
        return "application/pdf".equals(document.mimeType());
    }

    static PdfPageCoverage map(ExtractedDocument document) {
        if (!isPdf(document)) {
            return null;
        }
        var structure = document.metadata() == null ? null : document.metadata().pages();
        if (structure == null || structure.unitType() != PageUnitType.PAGE || structure.totalCount() < 1) {
            return new PdfPageCoverage(0, List.of());
        }
        int expectedPages = structure.totalCount();
        var failedPages = new HashSet<Integer>();
        if (document.ocrPageFailures() != null) {
            for (var failure : document.ocrPageFailures()) {
                int number = failure.page();
                if (number < 1 || number > expectedPages) {
                    return new PdfPageCoverage(expectedPages, List.of());
                }
                failedPages.add(number);
            }
        }
        var boundaries = new HashMap<Integer, PageBoundary>();
        if (structure.boundaries() != null) {
            for (var boundary : structure.boundaries()) {
                if (boundaries.putIfAbsent(boundary.pageNumber(), boundary) != null) {
                    // Duplicate offsets cannot establish which interval represents the page.
                    boundaries.clear();
                    break;
                }
            }
        }

        byte[] utf8 = document.content().getBytes(StandardCharsets.UTF_8);
        int byteCursor = 0;
        int charCursor = 0;
        var pages = new TreeMap<Integer, Page>();
        int previousPage = 0;
        var extractedPages = document.pages() == null ? List.<PageContent>of() : document.pages();
        for (var page : extractedPages) {
            int number = page.pageNumber();
            if (number <= previousPage || number > expectedPages) {
                return new PdfPageCoverage(expectedPages, List.of());
            }
            previousPage = number;
            if (failedPages.contains(number)) {
                continue;
            }
            String content = page.content();
            if (content == null || content.isBlank()) {
                // A missing text layer is insufficient evidence of an empty original page.
                pages.put(number, new Page(number, State.EMPTY_OR_UNEXTRACTED, null));
                continue;
            }

            MarkdownRange range = null;
            var boundary = boundaries.get(number);
            if (boundary != null && boundary.byteStart() >= byteCursor && boundary.byteEnd() > boundary.byteStart()
                    && boundary.byteEnd() <= utf8.length) {
                int start = (int) boundary.byteStart();
                int end = (int) boundary.byteEnd();
                byte[] pageBytes = content.getBytes(StandardCharsets.UTF_8);
                if (Arrays.equals(utf8, start, end, pageBytes, 0, pageBytes.length)) {
                    int charStart = charCursor + new String(utf8, byteCursor, start - byteCursor,
                            StandardCharsets.UTF_8).length();
                    charCursor = charStart + content.length();
                    byteCursor = end;
                    range = new MarkdownRange(charStart, charCursor);
                }
            }
            pages.put(number, new Page(number, State.PROCESSED_NONEMPTY, range));
        }
        for (int number : failedPages) {
            pages.put(number, new Page(number, State.OCR_FAILED, null));
        }
        return new PdfPageCoverage(expectedPages, List.copyOf(pages.values()));
    }
}
