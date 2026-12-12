package dev.docindex.core.clean;

import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.InputSnapshot;
import dev.docindex.core.chunk.HeadingChunker;
import dev.docindex.core.parser.MarkdownIrParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DocumentCleanerTest {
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
