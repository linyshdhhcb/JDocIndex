package dev.docindex.parser.xberg;

import dev.docindex.api.DocumentStructure;
import dev.docindex.api.ParserResources;
import dev.docindex.api.DocumentStructure.Cell;
import dev.docindex.api.DocumentStructure.Formula;
import dev.docindex.api.DocumentStructure.Grid;
import dev.docindex.api.DocumentStructure.Metadata;
import dev.docindex.api.DocumentStructure.Node;
import dev.docindex.api.DocumentStructure.Table;
import io.xberg.DocumentNode;
import io.xberg.ExtractedDocument;
import io.xberg.NodeContent;
import io.xberg.TableGrid;

import java.util.List;
import java.io.IOException;
import java.nio.file.Path;

final class XbergStructure {
    private XbergStructure() {}

    static DocumentStructure map(Path snapshot, ExtractedDocument document, ParserResources resources) throws IOException {
        var metadata = document.metadata();
        var tree = document.document();
        return new DocumentStructure(document.mimeType(), "xberg-1.5.4",
                metadata == null ? null : new Metadata(metadata.title(), metadata.authors(), metadata.language(),
                        metadata.ocrUsed()),
                tree == null ? List.of() : tree.nodes().stream().map(XbergStructure::node).toList(),
                document.tables() == null ? List.of() : document.tables().stream()
                        .map(table -> new Table(table.tableId(), table.pageNumber(), table.cells())).toList(),
                document.formulas() == null ? List.of() : document.formulas().stream()
                        .map(formula -> new Formula(formula.latex(), formula.page())).toList(),
                document.children() == null ? 0 : document.children().size(), resources,
                XbergDocxPages.DOCX.equals(document.mimeType()) ? DocxSource.read(snapshot) : null);
    }

    private static Node node(DocumentNode node) {
        var content = node.content();
        String text = switch (content) {
            case NodeContent.Heading h -> h.text();
            case NodeContent.Title t -> t.text();
            case NodeContent.Group g -> g.headingText().or(g::label).orElse(null);
            case NodeContent.Paragraph p -> p.text();
            case NodeContent.ListItem i -> i.text();
            case NodeContent.Code c -> c.text();
            case NodeContent.Formula f -> f.text();
            case NodeContent.Comment c -> c.text();
            case NodeContent.Footnote f -> f.text();
            case NodeContent.Citation c -> c.text();
            case NodeContent.RawBlock b -> b.content();
            case NodeContent.Image i -> i.description().orElse(null);
            case NodeContent.Slide s -> s.title().orElse(null);
            case NodeContent.Admonition a -> a.title().orElse(null);
            case NodeContent.DefinitionItem i -> i.definition();
            default -> null;
        };
        return new Node(node.id(), content.getClass().getSimpleName(), node.parent(), node.children(), text,
                node.page(), node.pageEnd(), content instanceof NodeContent.Heading h ? (int) h.level() : null,
                content instanceof NodeContent.Table t ? grid(t.grid()) : null,
                content instanceof NodeContent.Image image ? image.imageIndex().orElse(null) : null);
    }

    private static Grid grid(TableGrid table) {
        return new Grid(table.rows(), table.cols(), table.cells().stream().map(cell -> new Cell(cell.row(),
                cell.col(), cell.content(), cell.rowSpan(), cell.colSpan(), cell.isHeader())).toList());
    }
}
