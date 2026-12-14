package dev.docindex.core.parser;

import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PdfPageCoverage.MarkdownRange;
import dev.docindex.api.PdfPageCoverage.Page;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static dev.docindex.api.PdfPageCoverage.State.PROCESSED_NONEMPTY;
import static org.junit.jupiter.api.Assertions.*;

class PdfColumnOrderTest {
    private final String original = "A1 B1\n\nA2 B2\n末页";
    private final PdfPageCoverage pages = new PdfPageCoverage(2, List.of(
            new Page(1, PROCESSED_NONEMPTY, new MarkdownRange(0, 12)),
            new Page(2, PROCESSED_NONEMPTY, new MarkdownRange(13, 15))));

    @Test void preservesPageBoundariesAndLeavesUncertainLayoutsAlone() throws IOException {
        assertEquals(original, PdfColumnOrder.apply(original, pages, Map.of()));
        String result = PdfColumnOrder.apply(original, pages, Map.of(1, List.of(2, 2)));
        assertEquals("A1\nA2\n\nB1\nB2", result.substring(0, 12));
        assertEquals("末页", result.substring(13));
    }

    @Test void retainsSpanningTitlesAndFootersAroundThreeColumns() throws IOException {
        String text = "# Title\n\nA1 B1 C1\n\nA2 B2 C2\nFooter";
        var coverage = new PdfPageCoverage(1, List.of(
                new Page(1, PROCESSED_NONEMPTY, new MarkdownRange(0, text.length()))));
        assertEquals("# Title\n\nA1\nA2\n\nB1\nB2\nC1\nC2\nFooter",
                PdfColumnOrder.apply(text, coverage, Map.of(1, List.of(-3, 1, 2, 2, 5, 2, 5))));
        assertThrows(IOException.class, () -> PdfColumnOrder.apply(text, coverage,
                Map.of(1, List.of(-3, 1, 2, 2, 5, 2, 3))));
    }

    @Test void rejectsOffsetsThatWouldRemoveTextOrReferToMissingPages() {
        for (var hints : List.of(Map.of(1, List.of(1, 2)), Map.of(1, List.of(2)),
                Map.of(3, List.of(2, 2)), Map.of(1, List.of(2, 999)))) {
            assertThrows(IOException.class, () -> PdfColumnOrder.apply(original, pages, hints));
        }
    }
}
