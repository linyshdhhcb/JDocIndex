package dev.docindex.parser.xberg;

import dev.docindex.api.PdfBlankPageVerifier;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PdfPageCoverage.MarkdownRange;
import dev.docindex.api.PdfPageCoverage.Page;
import dev.docindex.api.PdfPageCoverage.State;
import io.xberg.ExtractedDocument;
import io.xberg.PageContent;
import io.xberg.PageUnitType;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;

final class XbergPdfPages {
    private XbergPdfPages() {
    }

    private static boolean isPdf(ExtractedDocument document) {
        return "application/pdf".equals(document.mimeType());
    }

    static PdfPageCoverage map(Path snapshot, ExtractedDocument document) throws IOException {
        var coverage = map(document);
        if (coverage == null || coverage.pages().stream().noneMatch(p -> p.state() == State.EMPTY_OR_UNEXTRACTED)) {
            return coverage;
        }
        var verifier = ServiceLoader.load(PdfBlankPageVerifier.class).findFirst();
        if (verifier.isEmpty()) {
            return coverage;
        }
        Set<Integer> blanks = verifier.get().confirmedBlankPages(snapshot, coverage.expectedPages());
        return new PdfPageCoverage(coverage.expectedPages(), coverage.pages().stream()
                .map(page -> page.state() == State.EMPTY_OR_UNEXTRACTED && blanks.contains(page.number())
                        ? new Page(page.number(), State.PROCESSED_EMPTY_CONFIRMED, null) : page).toList());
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
        if (expectedPages > 2000) {
            throw new IllegalArgumentException("PDF exceeds page limit");
        }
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
            if (content == null || content.isBlank() || content.strip().matches("(?s)(?:!\\[[^\\]]*\\]\\([^)]*\\)\\s*)+")) {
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
        for (int i = 1; i <= expectedPages; i++) {
            pages.putIfAbsent(i, new Page(i, State.NOT_PROCESSED, null));
        }
        return new PdfPageCoverage(expectedPages, List.copyOf(pages.values()));
    }
}
