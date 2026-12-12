package dev.docindex.parser.xberg;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PptxSlideSourceTest {
    @Test
    void keepsSourceCountAndWithholdsVisibilityWhenTheNativeCountDisagrees() throws Exception {
        var fixture = Path.of(getClass().getResource("/fixtures/p1-slides-ordered.pptx").toURI());
        var source = PptxSlideSource.read(fixture, 2);
        assertEquals(3, source.expectedSlides());
        assertTrue(source.hidden().isEmpty());
    }
}
