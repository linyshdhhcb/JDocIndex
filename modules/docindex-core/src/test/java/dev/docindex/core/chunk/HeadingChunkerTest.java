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
    void repeatsBothXlsxHeaderRowsWithExactSourceRanges() {
        var ref = new XlsxSheet.Reference(1, "表", XlsxSheet.Visibility.VISIBLE);
        String header = "| 产品 |\n| --- |\n| 规格 |";
        String raw = header + "\n| 001.50 |\n| 002.50 |";
        var rows = List.of(new XlsxSheet.Range(0, 6), new XlsxSheet.Range(header.lastIndexOf('|', header.length()-2), header.length()),
                new XlsxSheet.Range(header.length()+1, raw.lastIndexOf('\n')),
                new XlsxSheet.Range(raw.lastIndexOf('\n')+1, raw.length()));
        var sheet = new XlsxSheet(ref, false, new XlsxSheet.Range(0, raw.length()), new XlsxSheet.Table(1, rows));
        var block = new ParsedDocument.Block(0, ParsedDocument.Kind.TABLE, List.of(), raw, 0, raw.length(),
                null, null, null, ref);
        var document = new ParsedDocument(1, input, List.of(block), null, null, List.of(), null, List.of(sheet));
        var chunks = new HeadingChunker(header.length() + 1 + "| 001.50 |".length(), 512, 64, 2).chunk(document, scope);
        assertEquals(2, chunks.size());
        for (int n = 0; n < 2; n++) {
            var chunk = chunks.get(n);
            assertTrue(chunk.text().startsWith(header + "\n"));
            assertEquals(new XlsxSheet.TableRows(1, 2), chunk.sourceRanges().getFirst().xlsxTableRows());
            assertEquals(new XlsxSheet.TableRows(n+3, n+3), chunk.sourceRanges().getLast().xlsxTableRows());
        }
        assertThrows(HeadingChunker.BudgetExceeded.class,
                () -> new HeadingChunker(10, 512, 64, 2).chunk(document, scope));
    }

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

        assertEquals(4, chunks.size());
        assertEquals(ParsedDocument.Kind.CODE, chunks.get(1).kind());
        assertEquals(List.of("x", "x", "x"), chunks.stream().filter(c -> c.kind() == ParsedDocument.Kind.PARAGRAPH)
                .map(DocumentChunk::text).toList());
        assertEquals(4, chunks.stream().map(DocumentChunk::id).distinct().count());
        assertEquals(2, chunks.stream().map(DocumentChunk::embeddingInputSha256).distinct().count());
        assertEquals(chunks, chunker.chunk(document, scope));
        assertNotEquals(chunks.getFirst().id(), chunker.chunk(document,
                new Scope("tenant", "manuals", "pump", 2)).getFirst().id());
    }

    @Test
    void preservesFencedLanguageIndentationAndGroupsMathWithExplanation() {
        String code = "~~~java\n    int a = 1;\n    int b = 2;\n~~~";
        String markdown = code + "\n\n$$x^2$$\n\n平方说明。\n\n- one\n- two\n\n> quote";
        var chunks = new HeadingChunker(24).chunk(new MarkdownIrParser().parse(input, markdown), scope);
        var pieces = chunks.stream().filter(c -> c.kind() == ParsedDocument.Kind.CODE).toList();
        assertTrue(pieces.size() > 1);
        assertEquals(code, pieces.stream().map(DocumentChunk::text).collect(Collectors.joining()));
        assertTrue(pieces.stream().allMatch(c -> "java".equals(c.codeLanguage())));
        assertTrue(chunks.stream().anyMatch(c -> c.kind() == ParsedDocument.Kind.FORMULA
                && c.text().equals("$$x^2$$\n\n平方说明。") && c.sourceRanges().size() == 2));
        assertTrue(chunks.stream().anyMatch(c -> c.kind() == ParsedDocument.Kind.LIST));
        assertEquals(ParsedDocument.Kind.QUOTE, chunks.getLast().kind());
    }

    @Test
    void repeatsRenderedTableHeadersWithoutInventingExcelAddresses() {
        String header = "| mm | kg |\n| --- | --- |\n";
        String text = header + "| 001 | 1 |\n| 002 | 2 |\n| 003 | 3 |";
        var chunks = new HeadingChunker(40).chunk(new MarkdownIrParser().parse(input, text), scope);
        assertEquals(3, chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            assertTrue(chunk.text().startsWith(header));
            var row = chunk.sourceRanges().getLast();
            assertEquals(i + 2, row.tableSlice().firstRow());
            assertEquals("b0", row.tableSlice().tableId());
            assertTrue(row.xlsxSheet() == null && row.xlsxCellRange() == null && row.xlsxTableRows() == null);
        }
    }

    @Test
    void reservesHeadingTokensAndOverlapsOnlyWithinOneParagraph() {
        String text = "# 中文\n\n一二三四五六七八九十";
        var chunks = new HeadingChunker(2048, 8, 2).chunk(new MarkdownIrParser().parse(input, text), scope);
        assertEquals(List.of("一二三四五六", "五六七八九十"), chunks.stream().map(DocumentChunk::text).toList());
        assertTrue(chunks.stream().allMatch(c -> c.estimatedTokens() == 8));
        assertEquals(10, chunks.getLast().sourceRanges().getFirst().markdownStart());
        assertThrows(IllegalArgumentException.class, () -> new HeadingChunker(2048, 8, 8));
    }

    @Test
    void overlapsByEstimatedTokensAcrossLatinRunsAndKeepsExactOffsets() {
        String text = "abcdefghijklmnopqrstuvwxyz0123456789";
        var chunks = new HeadingChunker(2048, 6, 2).chunk(new MarkdownIrParser().parse(input, text), scope);
        assertEquals("abcdefghijklmnopqrstuvwx", chunks.getFirst().text());
        assertEquals(16, chunks.get(1).sourceRanges().getFirst().markdownStart());
        assertTrue(chunks.get(1).text().startsWith("qrstuvwx"));
        assertTrue(chunks.stream().allMatch(c -> c.estimatedTokens() <= 6));
    }

    @Test
    void keepsTheSpaceAfterASentenceThatExactlyFillsTheBudget() {
        String text = "Measure. Another sample.";
        var chunks = new HeadingChunker(8).chunk(new MarkdownIrParser().parse(input, text), scope);
        assertEquals(text, chunks.stream().map(DocumentChunk::text).collect(Collectors.joining()));
        assertTrue(chunks.stream().noneMatch(c -> c.text().isBlank()));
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
