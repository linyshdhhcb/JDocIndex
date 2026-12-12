package dev.docindex.core.chunk;

import dev.docindex.api.DocumentChunk;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParsedDocument;
import dev.docindex.api.XlsxSheet;
import dev.docindex.core.parser.MarkdownIrParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeadingChunkerTest {
    private final Scope scope = new Scope("tenant", "manuals", "pump", 1);
    private final InputSnapshot input = new InputSnapshot(Path.of("source.docx"), "source.docx", 7, "a".repeat(64));

    @Test
    void mergesShortParagraphsWithinOneHeadingAndKeepsOriginalRanges() {
        String markdown = "# Spec\n\n001.50 bar\n\n保留。\n\n# Install\n\nStep one.\n";
        var document = new MarkdownIrParser().parse(input, markdown);
        var chunks = new HeadingChunker(32).chunk(document, scope);

        assertEquals(2, chunks.size());
        assertEquals("Spec\n\n001.50 bar\n\n保留。", chunks.getFirst().embeddingInput());
        assertEquals(List.of("001.50 bar", "保留。"), chunks.getFirst().sourceRanges().stream()
                .map(range -> markdown.substring(range.markdownStart(), range.markdownEnd())).toList());
        assertEquals(List.of("Install"), chunks.getLast().headingPath());
    }

    @Test
    void splitsLongParagraphsWithoutCorruptingUnicodeOrDroppingText() {
        String paragraph = "This ends. 中文资料😀继续即使没有句号";
        String markdown = "# A\r\n\r\n" + paragraph;
        var chunks = new HeadingChunker(14).chunk(new MarkdownIrParser().parse(input, markdown), scope);

        assertTrue(chunks.size() > 1);
        assertEquals("This ends. ", chunks.getFirst().text());
        assertEquals(paragraph, chunks.stream().map(DocumentChunk::text).collect(Collectors.joining()));
        for (DocumentChunk chunk : chunks) {
            assertTrue(chunk.embeddingInput().codePointCount(0, chunk.embeddingInput().length()) <= 14);
            assertEquals(chunk.text(), chunk.sourceRanges().stream()
                    .map(range -> markdown.substring(range.markdownStart(), range.markdownEnd()))
                    .collect(Collectors.joining()));
            assertTrue(chunk.text().codePoints().noneMatch(value -> value >= 0xD800 && value <= 0xDFFF));
        }
    }

    @Test
    void keepsEqualParagraphsSeparateAcrossHeadingAndOpaqueBlockBoundaries() {
        String markdown = "# Spec\n\nx\n\n```\nconfidential\n```\n\nx\n\n# Spec\n\nx\n";
        var document = new MarkdownIrParser().parse(input, markdown);
        var chunker = new HeadingChunker(30);
        var chunks = chunker.chunk(document, scope);

        assertEquals(3, chunks.size());
        assertEquals(List.of("x", "x", "x"), chunks.stream().map(DocumentChunk::text).toList());
        assertEquals(3, chunks.stream().map(DocumentChunk::id).distinct().count());
        assertEquals(1, chunks.stream().map(DocumentChunk::embeddingInputSha256).distinct().count());
        assertEquals(chunks, chunker.chunk(document, scope));
        assertNotEquals(chunks.getFirst().id(), chunker.chunk(document,
                new Scope("tenant", "manuals", "pump", 2)).getFirst().id());
    }

    @Test
    void rejectsAHeadingThatConsumesTheWholeInputBudget() {
        var document = new MarkdownIrParser().parse(input, "# Spec\n\nX\n");
        assertThrows(IllegalArgumentException.class, () -> new HeadingChunker(6).chunk(document, scope));
    }

    @Test
    void repeatsTheSourceHeaderWhenOneDataRowExceedsTheRemainingBudget() {
        String header = "| 单位 |";
        String prefix = header + "\n| --- |\n";
        String data = "| 001.50 😀😀😀😀😀😀😀😀😀😀 bar |";
        String raw = prefix + data;
        var ref = new XlsxSheet.Reference(1, "压力", XlsxSheet.Visibility.VISIBLE);
        var table = new XlsxSheet.Table(1, List.of(new XlsxSheet.Range(0, header.length()),
                new XlsxSheet.Range(prefix.length(), raw.length())));
        var body = new XlsxSheet.Range(0, raw.length());
        var sheet = new XlsxSheet(ref, false, body, table);
        var block = new ParsedDocument.Block(0, ParsedDocument.Kind.PARAGRAPH, List.of("压力"), raw,
                0, raw.length(), null, null, null, ref);
        var document = new ParsedDocument(1, input, List.of(block), null, null, List.of(), null, List.of(sheet));
        var chunks = new HeadingChunker(27).chunk(document, scope);
        assertTrue(chunks.size() > 1);
        var recovered = new StringBuilder();
        for (var chunk : chunks) {
            var range = chunk.sourceRanges().getLast();
            assertEquals(new XlsxSheet.TableRows(2, 2), range.xlsxTableRows());
            String slice = raw.substring(range.markdownStart(), range.markdownEnd());
            assertEquals(prefix + slice, chunk.text());
            assertTrue(chunk.embeddingInput().codePointCount(0, chunk.embeddingInput().length()) <= 27);
            assertTrue(slice.codePoints().noneMatch(c -> c >= 0xD800 && c <= 0xDFFF));
            recovered.append(slice);
        }
        assertEquals(data, recovered.toString());
        var fallback = new HeadingChunker(12).chunk(document, scope);
        assertEquals(raw, fallback.stream().map(DocumentChunk::text).collect(Collectors.joining()));
    }
}
