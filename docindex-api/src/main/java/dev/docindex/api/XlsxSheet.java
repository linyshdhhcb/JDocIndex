package dev.docindex.api;

import java.util.List;
import java.util.Objects;

/** A source worksheet, including confirmed empty sheets absent from the Markdown. */
public record XlsxSheet(Reference source, boolean empty, Range body, Table table, Evidence evidence) {
    public XlsxSheet(Reference source, boolean empty, Range body, Table table) {
        this(source, empty, body, table, null);
    }

    public XlsxSheet(Reference source, boolean empty, Range body) {
        this(source, empty, body, null);
    }

    public XlsxSheet {
        Objects.requireNonNull(source, "source");
        if (evidence != null && evidence.aligned() && (table == null || empty
                || (long) table.columns() * table.rows().size() != evidence.cells().size())) {
            throw new IllegalArgumentException("Excel evidence does not cover the table");
        }
        if (!empty && body == null) {
            throw new IllegalArgumentException("Missing nonempty worksheet body");
        }
        if (table != null && (empty || table.rows().getFirst().start() < body.start()
                || table.rows().getLast().end() > body.end())) {
            throw new IllegalArgumentException("Table rows must belong to a nonempty worksheet");
        }
    }

    /** Exact row-group coordinates only when the entire source rectangle was matched. */
    public String cellRange(TableRows rows, int start, int end) {
        if (rows == null || evidence == null || !evidence.aligned()
                || start != table.rows().get(rows.firstRow() - 1).start()
                || end < table.rows().get(rows.lastRow() - 1).end()) {
            return null;
        }
        String first = evidence.cells().get((rows.firstRow() - 1) * table.columns()).address();
        String last = evidence.cells().get(rows.lastRow() * table.columns() - 1).address();
        return first.equals(last) ? first : first + ":" + last;
    }

    public record Evidence(String provider, boolean aligned, List<Cell> cells, List<String> mergedRanges) {
        public Evidence {
            Objects.requireNonNull(provider);
            cells = List.copyOf(cells);
            mergedRanges = List.copyOf(mergedRanges);
        }
    }

    /** Raw values are from the stored XML. Formula results are cached by the source workbook. */
    public record Cell(String address, String type, String raw, String display, String format, String formula,
                       String cachedType, String cachedValue, String calculationStatus, String calculatedValue) {
        public Cell(String address, String type, String raw, String display, String format, String formula,
                    String cachedType, String cachedValue) {
            this(address, type, raw, display, format, formula, cachedType, cachedValue, null, null);
        }

        public Cell {
            Objects.requireNonNull(address);
            Objects.requireNonNull(type);
            Objects.requireNonNull(display);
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

    /** Ordered Markdown spans of the rows of a single verified native table, including the header. */
    public record Table(int columns, List<Range> rows) {
        public Table {
            rows = List.copyOf(rows);
            if (columns < 1 || rows.isEmpty()) {
                throw new IllegalArgumentException("Missing table columns or rows");
            }
            int end = 0;
            for (var row : rows) {
                if (row.start() < end) {
                    throw new IllegalArgumentException("Overlapping or unordered table rows");
                }
                end = row.end();
            }
        }

        public TableRows rowsFor(int start, int end) {
            if (start >= end || start < rows.getFirst().start() || end > rows.getLast().end()) {
                return null;
            }
            int first = firstEndingAfter(start);
            int last = firstEndingAfter(end - 1);
            if (rows.get(last).start() >= end) {
                last--;
            }
            return last < first ? null : new TableRows(first + 1, last + 1);
        }

        private int firstEndingAfter(int offset) {
            int low = 0;
            int high = rows.size() - 1;
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (rows.get(mid).end() <= offset) {
                    low = mid + 1;
                } else {
                    high = mid;
                }
            }
            return low;
        }
    }

    /** Inclusive one-based row numbers within the extracted table. The header is row 1. */
    public record TableRows(int firstRow, int lastRow) {
        public TableRows {
            if (firstRow < 1 || lastRow < firstRow) {
                throw new IllegalArgumentException("Invalid table row range");
            }
        }
    }

    /** Half-open UTF-16 offsets in the exported Markdown. */
    public record Range(int start, int end) {
        public Range {
            if (start < 0 || end <= start) {
                throw new IllegalArgumentException("Invalid worksheet range");
            }
        }
    }
}
