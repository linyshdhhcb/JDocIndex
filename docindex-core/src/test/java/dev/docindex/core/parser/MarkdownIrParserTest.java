package dev.docindex.core.parser;

import dev.docindex.api.InputSnapshot;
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
