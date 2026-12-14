package dev.docindex.api;

import java.util.List;
import java.util.Objects;

/** One-based PDF page evidence. A gap indicates a page whose processing could not be verified. */
public record PdfPageCoverage(int expectedPages, List<Page> pages) {
    public PdfPageCoverage {
        pages = List.copyOf(pages);
        int previousPage = 0;
        int previousEnd = 0;
        if (expectedPages < 0) {
            throw new IllegalArgumentException("Invalid PDF page count");
        }
        for (var page : pages) {
            var range = page.markdownRange();
            if (page.number() <= previousPage || page.number() > expectedPages
                    || range != null && range.start() < previousEnd) {
                throw new IllegalArgumentException("Invalid PDF page coverage");
            }
            previousPage = page.number();
            if (range != null) {
                previousEnd = range.end();
            }
        }
    }

    public enum State { PROCESSED_NONEMPTY, PROCESSED_EMPTY_CONFIRMED, EMPTY_OR_UNEXTRACTED, OCR_FAILED, NOT_PROCESSED }

    public record Page(int number, State state, MarkdownRange markdownRange) {
        public Page {
            Objects.requireNonNull(state, "state");
            if (number < 1 || markdownRange != null && state != State.PROCESSED_NONEMPTY) {
                throw new IllegalArgumentException("Invalid PDF page evidence");
            }
        }
    }

    /** Half-open UTF-16 interval in the Markdown artifact with verified PDF page attribution. */
    public record MarkdownRange(int start, int end) {
        public MarkdownRange {
            if (start < 0 || end <= start) {
                throw new IllegalArgumentException("Invalid PDF page Markdown range");
            }
        }
    }
}
