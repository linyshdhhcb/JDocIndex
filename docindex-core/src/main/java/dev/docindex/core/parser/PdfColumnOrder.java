package dev.docindex.core.parser;

import dev.docindex.api.PdfPageCoverage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Reorder only original text using worker-supplied space offsets within each nonblank line. */
final class PdfColumnOrder {
    private PdfColumnOrder() {}

    static String apply(String markdown, PdfPageCoverage coverage, Map<Integer, List<Integer>> columns)
            throws IOException {
        if (columns.isEmpty()) return markdown;
        if (coverage == null) throw new IOException("Unexpected column evidence without pages");
        var result = new StringBuilder(markdown);
        int applied = 0;
        for (var page : coverage.pages()) {
            var offsets = columns.get(page.number());
            if (offsets == null) continue;
            var range = page.markdownRange();
            if (range == null || range.end() > markdown.length() || offsets.size() < 2
                    || offsets.size() > 403 || range.end() - range.start() > 32000) {
                throw new IOException("Invalid column page or row count");
            }
            String original = markdown.substring(range.start(), range.end());
            var rows = original.lines().filter(line -> !line.isBlank()).toList();
            // Legacy hints list one space per row. New hints describe a contiguous column band.
            boolean band = offsets.getFirst() < 0;
            int width = band ? -offsets.getFirst() : 2;
            if (width < 2 || width > 3 || band && offsets.size() < 3) throw new IOException("Invalid column header");
            int start = band ? offsets.get(1) : 0;
            int count = band ? offsets.get(2) : rows.size();
            int next = band ? 3 : 0;
            if (rows.size() > 200 || start < 0 || count < 2 || count > rows.size() || start > rows.size() - count
                    || offsets.size() != next + count * (width - 1)) throw new IOException("Incomplete PDF column evidence");
            var columnsText = new ArrayList<List<String>>();
            for (int i = 0; i < width; i++) columnsText.add(new ArrayList<>());
            for (String row : rows.subList(start, start + count)) {
                int from = 0;
                for (int i = 0; i < width; i++) {
                    int to = i == width - 1 ? row.length() : offsets.get(next++);
                    if (to <= from || to > row.length() || i < width - 1 && (to >= row.length() || row.charAt(to) != ' ')) {
                        throw new IOException("Invalid PDF column boundary");
                    }
                    columnsText.get(i).add(row.substring(from, to));
                    from = to + 1;
                }
            }
            int first = 0;
            for (String prefix : rows.subList(0, start)) first = original.indexOf(prefix, first) + prefix.length();
            first = original.indexOf(rows.get(start), first);
            int last = first;
            for (String row : rows.subList(start, start + count)) last = original.indexOf(row, last) + row.length();
            var parts = columnsText.stream().map(column -> String.join("\n", column)).toList();
            int extra = last - first - String.join("\n", parts).length();
            if (extra < 0) throw new IOException("Invalid column separators");
            var ordered = new StringBuilder(parts.getFirst());
            for (int i = 1; i < width; i++) {
                if (extra > 0) {
                    ordered.append('\n');
                    extra--;
                }
                ordered.append('\n').append(parts.get(i));
            }
            result.replace(range.start() + first, range.start() + last, ordered.append("\n".repeat(extra)).toString());
            applied++;
        }
        if (applied != columns.size()) throw new IOException("Unknown page in column evidence");
        return result.toString();
    }
}
