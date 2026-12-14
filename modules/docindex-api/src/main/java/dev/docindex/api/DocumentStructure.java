package dev.docindex.api;

import java.util.List;
import java.util.Objects;

/** Native extraction order. Page labels here are parser observations, not verified source coordinates. */
public record DocumentStructure(String mimeType, String parser, Metadata metadata, List<Node> nodes,
                                List<Table> tables, List<Formula> formulas, int attachmentCount,
                                ParserResources resources, WordSource wordSource) {
    public DocumentStructure {
        Objects.requireNonNull(mimeType);
        Objects.requireNonNull(parser);
        nodes = List.copyOf(nodes);
        tables = List.copyOf(tables);
        formulas = List.copyOf(formulas);
        if (attachmentCount < 0 || nodes.size() > 100_000) {
            throw new IllegalArgumentException("Invalid structure size");
        }
        boolean[] linked = new boolean[nodes.size()];
        for (int i = 0; i < nodes.size(); i++) {
            var node = nodes.get(i);
            for (int child : node.children()) {
                if (child <= i || child >= nodes.size() || linked[child]
                        || !Objects.equals(nodes.get(child).parent(), i)) {
                    throw new IllegalArgumentException("Invalid document tree link");
                }
                linked[child] = true;
            }
            if (linked[i] != (node.parent() != null)) {
                throw new IllegalArgumentException("Unresolved document parent");
            }
        }
    }

    /** Separate OOXML observations in main-document order, with zero-based table and cell coordinates. */
    public record WordSource(List<Merge> merges, List<String> reviewReasons) {
        public WordSource {
            merges = List.copyOf(merges);
            reviewReasons = List.copyOf(reviewReasons);
        }
    }

    public record Merge(int table, int row, int column, int rowSpan, int colSpan, String text) {}

    public record Metadata(String title, List<String> authors, String language, Boolean ocrUsed) {
        public Metadata {
            authors = authors == null ? List.of() : List.copyOf(authors);
        }
    }

    public record Node(String id, String type, Integer parent, List<Integer> children, String text,
                       Integer nativePage, Integer nativePageEnd, Integer headingLevel, Grid grid, Integer imageIndex) {
        public Node {
            Objects.requireNonNull(id);
            Objects.requireNonNull(type);
            children = List.copyOf(children);
        }
    }

    public record Grid(int rows, int columns, List<Cell> cells) {
        public Grid {
            cells = List.copyOf(cells);
            if (rows < 0 || columns < 0) {
                throw new IllegalArgumentException("Invalid grid size");
            }
            for (var cell : cells) {
                if (cell.row() < 0 || cell.row() >= rows || cell.column() < 0 || cell.column() >= columns
                        || cell.rowSpan() != null && (cell.rowSpan() < 1 || cell.rowSpan() > rows - cell.row())
                        || cell.colSpan() != null && (cell.colSpan() < 1 || cell.colSpan() > columns - cell.column())) {
                    throw new IllegalArgumentException("Cell outside grid");
                }
            }
        }
    }

    public record Cell(int row, int column, String content, Integer rowSpan, Integer colSpan, Boolean header) {}

    /** The independent top-level string view has no implied mapping to a tree grid. */
    public record Table(String id, Integer nativePage, List<List<String>> cells) {
        public Table {
            cells = cells.stream().map(List::copyOf).toList();
        }
    }

    public record Formula(String latex, Integer nativePage) {}
}
