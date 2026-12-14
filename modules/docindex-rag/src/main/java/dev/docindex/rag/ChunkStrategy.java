package dev.docindex.rag;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/** All coordinates refer to the same immutable input, UTF-16, half-open. */
@FunctionalInterface
public interface ChunkStrategy {
    List<Span> split(String text) throws IOException, InterruptedException;

    record Span(int start, int end, int parentStart, int parentEnd) {
        public Span(int start, int end) { this(start, end, start, end); }
        public Span {
            if (parentStart < 0 || start < parentStart || end <= start || parentEnd < end) {
                throw new IllegalArgumentException("invalid span");
            }
        }
        public String text(String source) { return source.substring(start, end); }
        public String parent(String source) { return source.substring(parentStart, parentEnd); }
    }

    static List<Span> checked(ChunkStrategy splitter, String text) throws IOException, InterruptedException {
        Objects.requireNonNull(text);
        var spans = List.copyOf(splitter.split(text));
        int previous = -1, covered = 0;
        for (var span : spans) {
            if (span.start <= previous || span.end <= covered || span.parentEnd > text.length()
                    || !boundary(text, span.start) || !boundary(text, span.end)
                    || !boundary(text, span.parentStart) || !boundary(text, span.parentEnd)
                    || span.text(text).isBlank() || !blankGap(text, covered, span.start)) {
                throw new IllegalArgumentException("invalid, unordered or lossy chunk range");
            }
            previous = span.start;
            covered = span.end;
        }
        if (!blankGap(text, covered, text.length())) throw new IllegalArgumentException("uncovered text");
        return spans;
    }

    private static boolean blankGap(String text, int a, int b) {
        return a >= b || text.substring(a, b).isBlank();
    }

    private static boolean boundary(String text, int i) {
        return i == 0 || i == text.length() || !Character.isSurrogatePair(text.charAt(i - 1), text.charAt(i));
    }
}
