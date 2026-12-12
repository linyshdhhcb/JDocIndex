package dev.docindex.api;

import java.util.Objects;

/** A source worksheet, including confirmed empty sheets absent from the Markdown. */
public record XlsxSheet(Reference source, boolean empty, Range body) {
    public XlsxSheet {
        Objects.requireNonNull(source, "source");
        if (!empty && body == null) {
            throw new IllegalArgumentException("Missing nonempty worksheet body");
        }
    }

    /** One-based position and exact name from the original workbook. */
    public record Reference(int position, String name, Visibility visibility) {
        public Reference {
            if (position < 1 || name == null || name.isBlank()) {
                throw new IllegalArgumentException("Invalid worksheet reference");
            }
            Objects.requireNonNull(visibility, "visibility");
        }
    }

    public enum Visibility { VISIBLE, HIDDEN, VERY_HIDDEN }

    /** Half-open UTF-16 offsets in the exported Markdown. */
    public record Range(int start, int end) {
        public Range {
            if (start < 0 || end <= start) {
                throw new IllegalArgumentException("Invalid worksheet range");
            }
        }
    }
}
