package dev.docindex.core.parser;

import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.core.chunk.HeadingChunker;
import dev.docindex.api.ParsedDocument.Kind;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkdownIrParserTest {
    private final InputSnapshot input = new InputSnapshot(Path.of("source.docx"), "source.docx", 7, "a".repeat(64));
    private final MarkdownIrParser parser = new MarkdownIrParser();

    @Test
    void recordsHeadingsAndExactMarkdownRangesAcrossCrlfLines() {
        String markdown = "# 设备\r\n\r\n### **规格**\r\n\r\n额定值 001.50 bar 😀\r\n第二行\r\n\r\n## 安装\r\n\r\n保持原文。\r\n";
        var document = parser.parse(input, markdown);
        var blocks = document.blocks();

        assertEquals(input, document.input());
        assertEquals(List.of(Kind.HEADING, Kind.HEADING, Kind.PARAGRAPH, Kind.HEADING, Kind.PARAGRAPH),
                blocks.stream().map(block -> block.kind()).toList());
        assertEquals(List.of("设备", "规格"), blocks.get(2).headingPath());
        assertEquals(List.of("设备", "安装"), blocks.get(4).headingPath());
        assertEquals("额定值 001.50 bar 😀\r\n第二行", blocks.get(2).rawContent());
        blocks.forEach(block -> assertEquals(block.rawContent(),
                markdown.substring(block.markdownStart(), block.markdownEnd())));
    }

    @Test
    void keepsTitlesAndParagraphsWithinTheirVerifiedSlides() {
        String markdown = "# Only slide one\n\nFirst.\n\nSecond.\n\nThird.";
        int next = markdown.indexOf("Second.");
        int last = markdown.indexOf("Third.");
        var slides = new PptxSlideCoverage(3, true, List.of(
                new PptxSlideCoverage.Slide(1, false, null, new PptxSlideCoverage.Range(0, next)),
                new PptxSlideCoverage.Slide(2, true, null, new PptxSlideCoverage.Range(next, last)),
                new PptxSlideCoverage.Slide(3, false, null, new PptxSlideCoverage.Range(last, markdown.length()))));
        var document = parser.parse(input, markdown, null, ParserDiagnostics.EMPTY, List.of(), slides);
        var chunks = new HeadingChunker(256).chunk(document, new Scope("test", "decks", "example", 1));
        assertEquals(List.of("First.", "Second.", "Third."), chunks.stream().map(c -> c.text()).toList());
        assertEquals("Second.", chunks.get(1).embeddingInput());
        assertEquals("Third.", chunks.get(2).embeddingInput());
    }

    @Test
    void keepsHeadingLookingCodeInAnOpaqueBlock() {
        String markdown = "Setup\n=====\n\n```sh\n# kept as code\n  printf '%s' 0007\n```\n\nAnd then.\n";
        var blocks = parser.parse(input, markdown).blocks();

        assertEquals(List.of(Kind.HEADING, Kind.OTHER, Kind.PARAGRAPH),
                blocks.stream().map(block -> block.kind()).toList());
        assertEquals("```sh\n# kept as code\n  printf '%s' 0007\n```", blocks.get(1).rawContent());
        assertEquals(List.of("Setup"), blocks.get(2).headingPath());
        assertTrue(parser.parse(input, "\n").blocks().isEmpty());
    }

    @Test
    void keepsLinkDefinitionsAndListsInMarkdownOrder() {
        String markdown = "[manual]: https://example.invalid\n\nSee [manual].\n\n- Step 1\n- Step 2\n";
        var blocks = parser.parse(input, markdown).blocks();

        assertEquals(List.of(Kind.OTHER, Kind.PARAGRAPH, Kind.OTHER),
                blocks.stream().map(block -> block.kind()).toList());
        assertEquals("[manual]: https://example.invalid", blocks.getFirst().rawContent());
        assertEquals("- Step 1\n- Step 2", blocks.getLast().rawContent());
    }
}
