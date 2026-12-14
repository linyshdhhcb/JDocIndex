package dev.docindex.parser.xberg;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class XbergPptxSlidesTest {
    @Test void requiresFullReconstructionAndPreservesImageOnlyGaps() {
        var pages = List.of("甲 🌍![](image_0.png)", "![](image_0.png)", "乙![$1](image_0.png)");
        String markdown = pages.getFirst() + "\n![](image_1.png)\n乙![$1](image_2.png)";
        var ranges = XbergPptxSlides.sequential(markdown, pages);
        assertEquals(3, ranges.size());
        assertNull(ranges.get(1));
        assertEquals("乙![$1](image_2.png)", markdown.substring(ranges.getLast().start(), ranges.getLast().end()));
        assertTrue(XbergPptxSlides.sequential(markdown + "unknown", pages).isEmpty());
        assertTrue(XbergPptxSlides.sequential(markdown.replace("乙", "丙"), pages).isEmpty());
        assertTrue(XbergPptxSlides.sequential(markdown.replace("image_1", "image_7"), pages).isEmpty());
    }
}
