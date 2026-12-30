package dev.docindex.rag;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SearchPlanTest {
    @org.junit.jupiter.api.RepeatedTest(12) void filteredMultilingualFusion() throws Exception {
        var doc = "X12 20kg 负载 X12 20kg 负载";
        var a = new Passage(UUID.randomUUID(), "cn", 2, new ChunkStrategy.Span(0, 11, 0, doc.length()), doc);
        var b = new Passage(UUID.randomUUID(), "cn", 2, new ChunkStrategy.Span(12, doc.length(), 0, doc.length()), doc);
        var c = new Passage(UUID.randomUUID(), "en", 3, new ChunkStrategy.Span(0, 7), "payload");
        var forbidden = new Passage(UUID.randomUUID(), "other", 1, b.span(), doc);
        for (double weight : List.of(0d, 1d)) {
            var hits = new SearchPlan(2, 3, weight, weight == 1, .9, 1).search(List.of(forbidden, a, b, c),
                    p -> p.revision() >= 2 && p.revision() <= 3 && Set.of("cn", "en").contains(p.source()),
                    "X12 20kg", List.of("payload"), ps -> {
                        assertFalse(ps.contains(forbidden));
                        return List.of(new Retrieval.Lane(1, new Bm25(ps)));
                    }, null);
            assertEquals(2, hits.size());
            var cn = hits.stream().filter(h -> h.hit().passage().source().equals("cn")).findFirst().orElseThrow();
            assertEquals(doc, cn.parent());
            assertEquals(List.of(a, b), cn.context());
            assertEquals(cn.hit().score(), cn.trace().getFirst().rrf(), 1e-8);
        }
    }

    @Test void strictFusionRemovesOnlyIdenticalPassages() throws Exception {
        var a = new Passage(UUID.randomUUID(), "table", 2, new ChunkStrategy.Span(0, 10), "first last");
        var b = new Passage(UUID.randomUUID(), "table", 2, new ChunkStrategy.Span(0, 10), "last first");
        var lane = new Retrieval.Lane(1, (q, limit) -> List.of(new VectorStore.Match(a.id(), 1),
                new VectorStore.Match(a.id(), .9), new VectorStore.Match(b.id(), .8)));
        var plan = new SearchPlan(2, 5, 1, false, 1, 0);
        var sameTerms = List.of(a, b);
        assertEquals(1, plan.search(sameTerms, p -> true, "first", List.of(), p -> List.of(lane), null).size());
        var strict = plan.byIdentity(sameTerms, "first", List.of(lane));
        assertEquals(List.of(a, b), strict.stream().map(hit -> hit.hit().passage()).toList());
        assertEquals(1, strict.getFirst().trace().size());
        assertEquals(2, strict.getLast().trace().getFirst().rank());
    }

    @Test void cacheBoundaries() throws Exception {
        var count = new java.util.concurrent.atomic.AtomicInteger();
        var m = new EmbeddingModel("model", 1, 8, texts -> {
            count.addAndGet(texts.size());
            return texts.stream().map(t -> List.of(1f)).toList();
        });
        var cache = new EmbeddingCache("a", m, 1);
        cache.model().embed(List.of("same", "same"));
        cache.model().embed(List.of("same", "new"));
        assertEquals(2, count.get());
        cache.model().embed(List.of("same"));
        cache.invalidate();
        cache.model().embed(List.of("same"));
        new EmbeddingCache("b", m, 1).model().embed(List.of("same"));
        assertEquals(5, count.get());
    }
}
