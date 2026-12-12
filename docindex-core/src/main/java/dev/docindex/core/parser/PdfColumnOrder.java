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
                    || offsets.size() > 200 || range.end() - range.start() > 32000) {
                throw new IOException("Invalid column page or row count");
            }
            String original = markdown.substring(range.start(), range.end());
            var rows = original.lines().filter(line -> !line.isBlank()).toList();
            if (rows.size() != offsets.size()) throw new IOException("Incomplete PDF column evidence");
            var left = new ArrayList<String>();
            var right = new ArrayList<String>();
            for (int i = 0; i < rows.size(); i++) {
                String row = rows.get(i);
                int split = offsets.get(i);
                if (split <= 0 || split >= row.length() - 1 || row.charAt(split) != ' ') {
                    throw new IOException("Invalid PDF column boundary");
                }
                left.add(row.substring(0, split));
                right.add(row.substring(split + 1));
            }
            // Spend the original space/newline budget without shifting any subsequent page.
            int extra = original.length() - left.stream().mapToInt(String::length).sum()
                    - right.stream().mapToInt(String::length).sum() - (2 * rows.size() - 1);
            if (extra < 0) throw new IOException("Invalid column separators");
            var ordered = new StringBuilder(original.length());
            for (var column : List.of(left, right)) {
                for (String line : column) {
                    if (!ordered.isEmpty()) ordered.append('\n');
                    ordered.append(line);
                }
                if (column == left && extra > 0) {
                    ordered.append('\n');
                    extra--;
                }
            }
            result.replace(range.start(), range.end(), ordered.append("\n".repeat(extra)).toString());
            applied++;
        }
        if (applied != columns.size()) throw new IOException("Unknown page in column evidence");
        return result.toString();
    }
}
