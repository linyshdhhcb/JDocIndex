package dev.docindex.core.parser;

import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.api.PptxSlideCoverage.Range;
import dev.docindex.api.PptxSlideCoverage.Slide;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PptxSlideOrderTest {
    @Test
    void preservesBlankSlidesUnicodeAndOriginalSeparatorsWhenMovingBodies() {
        String raw = "\r\nA\n\n😀!\r\n";
        var coverage = new PptxSlideCoverage(3, true, List.of(
                new Slide(3, true, null, new Range(2, 3)),
                new Slide(2, false, "notes only", null),
                new Slide(1, false, null, new Range(5, 8))));
        var result = coverage.inPresentationOrder(raw);
        assertEquals("\r\n😀!\n\nA\r\n", result.text());
        var slides = result.coverage().slides();
        assertEquals(new Range(2, 5), slides.getFirst().body());
        assertEquals(coverage.slides().get(1), slides.get(1));
        assertEquals(new Range(7, 8), slides.getLast().body());
        assertTrue(slides.getLast().hidden());
        assertEquals(result, result.coverage().inPresentationOrder(result.text()));
    }

    @Test
    void keepsRawMarkdownForReviewIfAnythingOutsideTheMovedBodiesIsUnaccountedFor() {
        for (String raw : List.of("A\n!B", "A\n\nB!")) {
            var coverage = new PptxSlideCoverage(2, true, List.of(
                    new Slide(2, false, null, new Range(0, 1)),
                    new Slide(1, false, null, new Range(3, 4))));
            var result = coverage.inPresentationOrder(raw);
            assertEquals(raw, result.text());
            assertFalse(result.coverage().sourceOrderVerified());
            assertTrue(result.coverage().slides().isEmpty());
        }
    }
}
