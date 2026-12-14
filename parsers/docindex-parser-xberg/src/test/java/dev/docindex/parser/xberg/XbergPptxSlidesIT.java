package dev.docindex.parser.xberg;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class XbergPptxSlidesIT {
    @Test
    void returnsPlaybackOrderThroughTheMarkdownAdapter() throws Exception {
        var fixture = Path.of(getClass().getResource("/fixtures/p1-slides-reordered.pptx").toURI());
        String markdown = new XbergTextExtractor().extractMarkdown(fixture);
        assertTrue(markdown.startsWith("## 验收 😀"));
        assertTrue(markdown.indexOf("001.50 bar") < markdown.indexOf("12.75%"));
    }
}
