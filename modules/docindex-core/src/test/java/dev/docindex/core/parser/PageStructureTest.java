package dev.docindex.core.parser;

import dev.docindex.api.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PageStructureTest {
    @Test void validatesCoverage() throws Exception {
        var coverage = new PdfPageCoverage(1, List.of(new PdfPageCoverage.Page(1,
                PdfPageCoverage.State.PROCESSED_NONEMPTY, new PdfPageCoverage.MarkdownRange(0, 4))));
        var node = new DocumentStructure.Node("page-1", "source-page", null, List.of(), null,
                1, 1, null, null, null);
        ForkedTextParser.validatePages(tree(List.of(node)), coverage);
        assertThrows(java.io.IOException.class, () -> ForkedTextParser.validatePages(tree(List.of()), coverage));
        assertThrows(java.io.IOException.class, () -> ForkedTextParser.validatePages(tree(List.of(node,node)), coverage));
    }

    private DocumentStructure tree(List<DocumentStructure.Node> nodes) {
        return new DocumentStructure("application/pdf", "external:test", null, nodes,
                List.of(), List.of(), 0, null, null);
    }
}
