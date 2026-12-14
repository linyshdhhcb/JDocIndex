package dev.docindex.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SplittersTest {
    @Test void decimalBoundaries() throws Exception {
        String text = "压力值002.75巴。";
        for (var strategy : List.of(Splitters.recursive(7),
                Splitters.semantic(EmbeddingModel.characterNgrams(256), 7, .99))) {
            var spans = ChunkStrategy.checked(strategy, text);
            assertTrue(spans.stream().anyMatch(span -> span.text(text).contains("002.75")));
            assertTrue(spans.stream().allMatch(span -> span.text(text).length() <= 7));
        }
    }

    @Test void nestedUnicodeAndMarkdown() throws Exception {
        String text = "# 标题\r\n正文😀😀\n~~~java\n# code\n~~~\n## 二\n42";
        var parents = Splitters.structured(100);
        assertEquals(2, ChunkStrategy.checked(parents, text).size());
        for (int i = 1; i <= 30; i++) {
            var splitter = Splitters.parentChild(parents, Splitters.recursive(i));
            for (var span : ChunkStrategy.checked(splitter, text)) {
                assertTrue(span.parent(text).contains(span.text(text)));
                assertTrue(text.codePointCount(span.start(), span.end()) <= i);
            }
        }
    }

    @Test void guardCustomRanges() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> ChunkStrategy.checked(
                _ -> List.of(new ChunkStrategy.Span(0, 1)), "😀"));
        assertThrows(IllegalArgumentException.class, () -> ChunkStrategy.checked(_ -> List.of(), "lost"));
        assertTrue(ChunkStrategy.checked(Splitters.recursive(1), "  ").isEmpty());
    }

    @Test void semanticBreaksAndBudget() throws Exception {
        var model = EmbeddingModel.characterNgrams(256);
        String text = "甲乙。甲乙。\n\n菠萝。";
        assertEquals(2, ChunkStrategy.checked(Splitters.semantic(model, 20, .95), text).size());
        assertEquals(3, ChunkStrategy.checked(Splitters.semantic(model, 4, -1), text).size());
    }
}
