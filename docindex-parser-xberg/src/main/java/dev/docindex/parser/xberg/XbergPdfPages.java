package dev.docindex.parser.xberg;

import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PdfPageCoverage.MarkdownRange;
import dev.docindex.api.PdfPageCoverage.Page;
import dev.docindex.api.PdfPageCoverage.State;
import io.xberg.ExtractedDocument;
import io.xberg.PageContent;
import io.xberg.PageUnitType;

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
        var ranges = new XbergPageRanges(document.content(), structure.boundaries());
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

            var range = ranges.match(number, content);
            pages.put(number, new Page(number, State.PROCESSED_NONEMPTY,
                    range == null ? null : new MarkdownRange(range.start(), range.end())));
        }
        for (int number : failedPages) {
            pages.put(number, new Page(number, State.OCR_FAILED, null));
        }
        return new PdfPageCoverage(expectedPages, List.copyOf(pages.values()));
    }
}
