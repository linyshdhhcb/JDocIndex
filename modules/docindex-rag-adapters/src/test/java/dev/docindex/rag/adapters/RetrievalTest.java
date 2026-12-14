package dev.docindex.rag.adapters;

import dev.docindex.rag.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RetrievalTest {
    @Test void multimodalCandidatesAndFences(@TempDir Path root) throws Exception {
        var calls = new AtomicInteger();
        var local = EmbeddingModel.characterNgrams(128);
        var model = new EmbeddingModel("counted", 128, 16, texts -> {
            calls.incrementAndGet();
            return local.embed(texts);
        });
        try (var index = RagIndex.open(root, "manual", model, MemoryVectors::new)) {
            var split = Splitters.structured(100);
            index.put("a", 1, "Java 向量索引\n## 第二章\nPostgreSQL", split);
            index.put("b", 1, "Java 事务", split);
            int before = calls.get();
            var lexical = index.search("索引", 2, 5, 0, 1, List.of(), null);
            assertEquals("a", lexical.getFirst().passage().source());
            assertEquals(1, lexical.size());
            assertEquals(before, calls.get());
            var b = index.nearest("Java 事务", 1).getFirst().passage();
            var foreign = new VectorStore.Match(UUID.randomUUID(), 1);
            var hit = new VectorStore.Match(b.id(), 0);
            var extra = new Retrieval.Lane(5, (q, k) -> List.of(foreign, hit, hit));
            var hits = index.search("索引", 3, 5, 1, 1, List.of(extra), null);
            assertEquals("b", hits.getFirst().passage().source());
            assertEquals(3, hits.size());
            var boosted = index.search("索引", 1, 5, 1, 1, List.of(extra), Retrieval.phraseBoost(.9));
            assertEquals("a", boosted.getFirst().passage().source());
            assertThrows(IOException.class, () -> index.search("索引", 1, 5, 1, 1, List.of(), (q,c) -> List.of()));
            index.delete("b", 2);
            assertTrue(index.search("事务", 1, 5, 0, 1, List.of(extra), null).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> index.search("a", 5, 1, 1, 0, List.of(), null));
        }
    }

    @Test void languageAndTf() {
        assertEquals(List.of("java", "索", "引", "索引"), Bm25.tokens("ＪＡＶＡ 索引"));
        var passages = List.of("java java", "java sdk").stream().map(s -> new Passage(UUID.randomUUID(),
                s, 1, new ChunkStrategy.Span(0, s.length()), s)).toList();
        var matches = new Bm25(passages).retrieve("Java", 2);
        assertEquals(passages.getFirst().id(), matches.getFirst().id());
        assertTrue(matches.getFirst().similarity() > matches.getLast().similarity());
    }
}
