package dev.docindex.parser.xberg;

import dev.docindex.api.XlsxSheet;
import io.xberg.PageContent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class XlsxTableRows {
    private XlsxTableRows() {}

    static XlsxSheet.Table map(PageContent page, int offset) {
        if (page.tables() == null || page.tables().size() != 1) {
            return null;
        }
        var table = page.tables().getFirst();
        var cells = table.cells();
        if (table.pageNumber() != page.pageNumber() || cells == null || cells.isEmpty() || cells.getFirst().isEmpty()) {
            return null;
        }
        String body = page.content();
        int headingEnd = body.indexOf("\n\n");
        if (!body.startsWith("## ") || headingEnd < 0) {
            return null;
        }
        int cursor = headingEnd + 2;
        int columns = cells.getFirst().size();
        var rows = new ArrayList<XlsxSheet.Range>();
        for (var row : cells) {
            if (row.size() != columns || row.stream().anyMatch(XlsxTableRows::needsEscaping)) {
                return null;
            }
            String line = line(row);
            if (!body.startsWith(line, cursor)) {
                return null;
            }
            rows.add(new XlsxSheet.Range(offset + cursor, offset + cursor + line.length() - 1));
            cursor += line.length();
            if (rows.size() == 1) {
                String divider = line(Collections.nCopies(columns, "---"));
                if (!body.startsWith(divider, cursor)) {
                    return null;
                }
                cursor += divider.length();
            }
        }
        return cursor == body.length() ? new XlsxSheet.Table(columns, rows) : null;
    }

    private static String line(List<String> cells) {
        return "| " + String.join(" | ", cells) + " |\n";
    }

    private static boolean needsEscaping(String cell) {
        return cell == null || cell.indexOf('|') >= 0 || cell.indexOf('\n') >= 0 || cell.indexOf('\r') >= 0;
    }
}
