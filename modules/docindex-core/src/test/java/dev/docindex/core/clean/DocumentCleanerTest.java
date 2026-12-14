package dev.docindex.core.clean;

import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.DocumentStructure;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParsedDocument;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.core.chunk.HeadingChunker;
import dev.docindex.core.parser.MarkdownIrParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DocumentCleanerTest {
    @Test
    void marksOnlyRepeatedPageEdgesAndPreservesMatchingBodyText() {
        var snapshot = new InputSnapshot(Path.of("x.pdf"), "x.pdf", 1, "a".repeat(64));
        String page = "Manual\n\nManual\n\nPage footer";
        var pages = new ArrayList<PdfPageCoverage.Page>();
        for (int i = 0; i < 3; i++) {
            int start = (page.length() + 2) * i;
            pages.add(new PdfPageCoverage.Page(i + 1, PdfPageCoverage.State.PROCESSED_NONEMPTY,
                    new PdfPageCoverage.MarkdownRange(start, start + page.length())));
        }
        var document = new MarkdownIrParser().parse(snapshot, String.join("\n\n", page, page, page),
                new PdfPageCoverage(3, pages));
        var result = new DocumentCleaner().clean(document);
        assertEquals(9, result.blocks().size());
        String key = DocumentCleaner.evidenceId(document, document.blocks().get(1));
        for (String type : List.of("HEADER", "FOOTER", "WATERMARK", "TOC")) {
            var approved = new DocumentCleaner(java.util.Set.of(type + ":" + key)).clean(document);
            assertTrue(approved.flagged("APPROVED_" + type));
            assertEquals("", approved.blocks().get(1).cleanedContent());
            assertEquals("Manual", approved.blocks().get(4).cleanedContent());
            assertEquals("Manual", approved.blocks().get(0).cleanedContent());
        }
        assertThrows(IllegalArgumentException.class, () -> new DocumentCleaner(java.util.Set.of("TOC:invalid")));
        assertEquals(result, new DocumentCleaner(java.util.Set.of("TOC:" + "0".repeat(64))).clean(document));
        var filtered = new DocumentCleaner().clean(document, java.util.Set.of("Manual"), java.util.Set.of("Page footer"));
        var chunks = new HeadingChunker(100).chunk(document, new Scope("test", "c", "s", 1), filtered);
        assertEquals(List.of(1, 4, 7), chunks.stream().flatMap(c -> c.sourceRanges().stream())
                .map(r -> r.blockOrdinal()).toList());
        assertEquals(6, filtered.blocks().stream().filter(e -> e.cleanedContent().isEmpty()
                && e.changes().stream().anyMatch(c -> c.action().equals("EXCLUDE"))).count());
        assertEquals(result, new DocumentCleaner().clean(document,
                java.util.Set.of("Page footer"), java.util.Set.of("Manual")));
        for (int i = 0; i < 9; i++) {
            var block = result.blocks().get(i);
            assertEquals(block.rawContent(), block.cleanedContent());
            var rules = block.changes().stream().map(DocumentCleaner.Change::ruleId).toList();
            assertEquals(i % 3 == 0, rules.contains("REPEATED_HEADER"));
            assertEquals(i % 3 == 2, rules.contains("REPEATED_FOOTER"));
        }
    }

    @Test
    void navigationMarkRequiresHtmlEvidenceAndKeepsTheLinks() {
        String links = "[A](/a) | [B](/b) | [C](/c)";
        var snapshot = new InputSnapshot(Path.of("x.html"), "x.html", 1, "a".repeat(64));
        var plain = new MarkdownIrParser().parse(snapshot, links);
        var html = new ParsedDocument(plain.schemaVersion(), snapshot, plain.blocks(), null, plain.diagnostics(),
                List.of(), null, List.of(), new DocumentStructure("text/html", "test", null, List.of(),
                        List.of(), List.of(), 0, null, null));
        var cleaner = new DocumentCleaner();
        assertFalse(cleaner.clean(plain).flagged("HTML_NAVIGATION"));
        var result = cleaner.clean(html);
        assertTrue(result.flagged("HTML_NAVIGATION"));
        assertEquals(links, result.blocks().getFirst().cleanedContent());
    }

    @Test
    void auditsConservativeChangesAndMapsEverySplitBackAcrossRemovedCharacters() {
        String raw = "tem\u00ad\r\nperature\r\n-001.50 °C 12.75% ￥0008 m² 😀";
        var snapshot = new InputSnapshot(Path.of("x.md"), "x.md", 1, "a".repeat(64));
        var document = new MarkdownIrParser().parse(snapshot, raw + "\n\n" + raw + "\n\nbad\uFFFD");
        var clean = new DocumentCleaner().clean(document);
        assertEquals(raw, clean.blocks().getFirst().rawContent());
        assertTrue(clean.flagged("DUPLICATE"));
        assertTrue(clean.flagged("REPLACEMENT_CHARACTER"));
        assertTrue(clean.flagged("SOFT_HYPHEN_WRAP"));
        assertEquals("temperature\n-001.50 °C 12.75% ￥0008 m² 😀", clean.blocks().getFirst().cleanedContent());
        var chunks = new HeadingChunker(12).chunk(document, new Scope("test", "c", "s", 1));
        var restored = new StringBuilder();
        for (var chunk : chunks) {
            for (var ref : chunk.sourceRanges()) {
                if (ref.blockOrdinal() == 0) {
                    restored.append(raw, ref.markdownStart(), ref.markdownEnd());
                }
            }
        }
        assertEquals(raw, restored.toString());
    }
}
