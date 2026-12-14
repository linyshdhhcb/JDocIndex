package dev.docindex.api;

/** One-based DOCX pagination hint associated with a half-open Markdown UTF-16 range. */
public record DocxPageHint(int page, int markdownStart, int markdownEnd) {
    public DocxPageHint {
        if (page < 1 || markdownStart < 0 || markdownEnd <= markdownStart) {
            throw new IllegalArgumentException("Invalid DOCX page hint");
        }
    }
}
