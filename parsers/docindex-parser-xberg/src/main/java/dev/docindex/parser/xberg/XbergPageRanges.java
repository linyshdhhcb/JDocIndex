package dev.docindex.parser.xberg;

import io.xberg.PageBoundary;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Checks the binding's UTF-8 ranges against the exact Markdown and converts them in page order. */
final class XbergPageRanges {
    private static final java.util.regex.Pattern IMAGE =
            java.util.regex.Pattern.compile("!\\[[^\\]\\r\\n]*\\]\\([^()\\r\\n]*\\)");

    static boolean hasText(String content) {
        return content != null && !IMAGE.matcher(content).replaceAll("").isBlank();
    }

    private final Map<Integer, PageBoundary> boundaries = new HashMap<>();
    private final byte[] markdown;
    private int byteCursor;
    private int charCursor;

    XbergPageRanges(String markdown, List<PageBoundary> boundaries) {
        this.markdown = markdown.getBytes(StandardCharsets.UTF_8);
        if (boundaries != null) {
            for (var boundary : boundaries) {
                if (this.boundaries.putIfAbsent(boundary.pageNumber(), boundary) != null) {
                    this.boundaries.clear();
                    break;
                }
            }
        }
    }

    Range match(int page, String text) {
        var boundary = boundaries.get(page);
        if (boundary == null || boundary.byteStart() < byteCursor || boundary.byteEnd() <= boundary.byteStart()
                || boundary.byteEnd() > markdown.length) {
            return null;
        }
        int start = (int) boundary.byteStart();
        int end = (int) boundary.byteEnd();
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        if (!Arrays.equals(markdown, start, end, utf8, 0, utf8.length)) {
            return null;
        }
        int charStart = charCursor + new String(markdown, byteCursor, start - byteCursor, StandardCharsets.UTF_8)
                .length();
        charCursor = charStart + text.length();
        byteCursor = end;
        return new Range(charStart, charCursor);
    }

    record Range(int start, int end) {
    }
}
