package dev.docindex.rag.adapters;

import dev.docindex.rag.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CatalogTest {
    @Test void workingBudget(@TempDir Path root) throws Exception {
        try (var store = RagIndex.open(root, "budget", EmbeddingModel.characterNgrams(64), MemoryVectors::new,
                RagIndex.Recovery.REPLAY, new RagIndex.Limits(20, 1000, 1100), true)) {
            store.put("a", 1, "test ".repeat(8), Splitters.recursive(100));
            assertThrows(IOException.class, () -> store.put("b", 2, "test", Splitters.recursive(100)));
            assertThrows(IOException.class, () -> store.search("test", 1, 2, 1, 1, java.util.List.of(), null));
            assertEquals(1, store.nearest("test", 1).size());
        }
    }

    @Test void diskBackedCatalog(@TempDir Path root) throws Exception {
        for (int i = 0; i < 2; i++) {
            try (var store = RagIndex.open(root, "disk", EmbeddingModel.characterNgrams(64), MemoryVectors::new,
                    RagIndex.Recovery.REPLAY, RagIndex.Limits.unlimited(), true)) {
                if (i == 0) store.put("a", 1, "pressure", Splitters.recursive(32));
                assertEquals("pressure", store.search("pressure", 1).getFirst().passage().text());
                assertEquals("pressure", store.search("pressure", 1, 2, 1, 1, java.util.List.of(), null)
                        .getFirst().passage().text());
                if (i == 1) {
                    store.put("a", 2, "rail", Splitters.recursive(32));
                    assertEquals("rail", store.search("rail", 1).getFirst().passage().text());
                    store.delete("a", 3);
                }
            }
        }
    }

    @Test void portableRevisions(@TempDir Path root) throws Exception {
        try (var directory = RagIndex.open(root, "docs", EmbeddingModel.characterNgrams(128), MemoryVectors::new)) {
            dev.docindex.rag.RevisionStore store = directory;
            assertTrue(store.put("source", 1, "pressure", Splitters.recursive(32)));
            assertEquals("pressure", store.search("pressure", 1).getFirst().passage().text());
            assertTrue(store.delete("source", 2));
            assertTrue(store.search("pressure", 1).isEmpty());
        }
    }

    @Test void rollbackKeepsMovedAndDuplicateIds(@TempDir Path root) throws Exception {
        var base = EmbeddingModel.characterNgrams(64);
        var model = new EmbeddingModel(base.identity(), 64, 1, texts -> {
            if (texts.contains("fail")) throw new IOException("reject this chunk");
            return base.embed(texts);
        });
        var split = Splitters.recursive(4);
        try (var index = RagIndex.open(root, "dup", model, MemoryVectors::new)) {
            index.put("x", 1, "aaaabbbbaaaa", split);
            var before = index.nearest("aaaa", 3).stream().map(h -> h.passage().id()).toList();
            assertEquals(3, new java.util.HashSet<>(before).size());
            assertThrows(IOException.class, () -> index.put("x", 2, "aaaaaaaaccccfail", split));
            index.rollbackPending();
            assertEquals(before, index.nearest("aaaa", 5).stream().map(h -> h.passage().id()).toList());
            index.put("x", 2, "aaaaaaaabbbb", split);
            var after = index.nearest("aaaa", 3).stream().map(h -> h.passage().id()).toList();
            assertEquals(java.util.Set.copyOf(before), java.util.Set.copyOf(after));
        }
    }

    @Test void reuseMovedVectorsAcrossReopens(@TempDir Path dir) throws Exception {
        var base = EmbeddingModel.characterNgrams(64);
        var encoded = new AtomicInteger();
        var model = new EmbeddingModel(base.identity(), 64, 4, texts -> {
            encoded.addAndGet(texts.size());
            return base.embed(texts);
        });
        var split = Splitters.recursive(4);
        var vectors = new MemoryVectors("di_" + "1".repeat(32), 64);
        var writes = new AtomicInteger();
        var deletes = new AtomicInteger();
        var store = new VectorStore() {
            public void upsert(java.util.List<Point> points) {
                writes.addAndGet(points.size());
                vectors.upsert(points);
            }
            public void delete(java.util.List<java.util.UUID> ids) {
                deletes.addAndGet(ids.size());
                vectors.delete(ids);
            }
            public java.util.List<Match> search(java.util.List<Float> v, int n) { return vectors.search(v,n); }
            public void close() {}
        };
        try (var index = RagIndex.open(dir, "t", model, (n,d) -> store)) {
            index.put("x", 1, "aaaabbbbcccc", split);
            index.put("x", 2, "ccccaaaadddd", split);
            assertEquals(4, encoded.get());
            assertEquals(4, writes.get());
            assertEquals(1, deletes.get());
        }
        try (var index = RagIndex.open(dir, "t", model, (n,d) -> store)) {
            assertFalse(index.put("x", 2, "ccccaaaadddd", split));
            index.put("x", 3, "aaaaddddcccc", split);
            assertEquals(4, writes.get());
            assertEquals(1, deletes.get());
            assertEquals(3, index.nearest("aaaa", 3).size());
            index.delete("x", 4);
            assertEquals(4, deletes.get());
        }
    }

    @Test void capacityAndConcurrentQueries(@TempDir Path dir) throws Exception {
        var base = EmbeddingModel.characterNgrams(64);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var model = new EmbeddingModel(base.identity(), 64, 4, values -> {
            if (values.contains("slow")) {
                entered.countDown();
                if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("timeout");
            }
            return base.embed(values);
        });
        var split = Splitters.recursive(4);
        try (var index = RagIndex.open(dir, "t", model, MemoryVectors::new, RagIndex.Recovery.REPLAY,
                     new RagIndex.Limits(1, 5));
             var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            assertTrue(index.put("a", 1, "pump", split));
            assertThrows(IOException.class, () -> index.put("a", 2, "中文", split));
            assertThrows(IOException.class, () -> index.put("b", 1, "x", split));
            assertFalse(index.stats().pending());
            var slow = workers.submit(() -> index.nearest("slow", 1));
            try {
                assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS));
                var fast = workers.submit(() -> index.nearest("fast", 1));
                assertEquals("pump", fast.get(3, java.util.concurrent.TimeUnit.SECONDS).getFirst().passage().text());
                var close = workers.submit(() -> { index.close(); return true; });
                assertThrows(java.util.concurrent.TimeoutException.class, () -> close.get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
                release.countDown();
                assertTrue(close.get());
                assertEquals(1, slow.get().size());
            } finally { release.countDown(); }
        }
        assertThrows(IOException.class, () -> RagIndex.open(dir, "t", model, MemoryVectors::new,
                RagIndex.Recovery.REPLAY, new RagIndex.Limits(1, 3)));
    }

    @Test void replaceAndDeleteAcrossBatchBoundaries(@TempDir Path root) throws Exception {
        var model = EmbeddingModel.characterNgrams(64);
        var vectors = new MemoryVectors("test", 64);
        var query = model.embed(java.util.List.of("abc")).getFirst();
        try (var index = RagIndex.open(root, "tenant", model, (name, dimensions) -> vectors)) {
            var split = Splitters.recursive(3);
            index.put("a", 1, "abc".repeat(257), split);
            assertEquals(257, vectors.search(query, 300).size());
            index.put("a", 2, "xyz".repeat(128), split);
            assertEquals(128, vectors.search(query, 300).size());
            assertEquals(128, index.stats().passages());
            index.delete("a", 3);
            assertTrue(vectors.search(query, 300).isEmpty());
            assertEquals(0, index.stats().passages());
        }
    }

    @Test void compensatePoisonedBatchEvenAfterInterruptedRollback(@TempDir Path root) throws Exception {
        var local = EmbeddingModel.characterNgrams(64);
        var failCompensation = new java.util.concurrent.atomic.AtomicBoolean();
        var model = new EmbeddingModel(local.identity(), 64, 1, texts -> {
            if (texts.contains("bad") || failCompensation.get()) throw new IOException("rejected input");
            return local.embed(texts);
        });
        var split = Splitters.recursive(3);
        try (var index = RagIndex.open(root, "a", model, MemoryVectors::new)) {
            index.put("source", 1, "old", split);
            assertThrows(IOException.class, () -> index.put("source", 2, "newbad", split));
            assertTrue(index.stats().pending());
            failCompensation.set(true);
            assertThrows(IOException.class, index::rollbackPending);
        }
        failCompensation.set(false);
        try (var index = RagIndex.open(root, "a", model, MemoryVectors::new)) {
            assertEquals(1, index.stats().rollbacks());
            assertEquals("old", index.nearest("new", 1).getFirst().passage().text());
            assertThrows(IOException.class, () -> index.put("source", 2, "bad", split));
        }
        try (var index = RagIndex.open(root, "a", model, MemoryVectors::new, RagIndex.Recovery.ROLLBACK)) {
            assertFalse(index.stats().pending());
            assertEquals(1, index.stats().passages());
            assertTrue(index.put("source", 2, "yes", split));
            assertEquals(1, index.stats().completedWrites());
        }
    }

    @Test void recoverAndFence(@TempDir Path root) throws Exception {
        var local = EmbeddingModel.characterNgrams(64);
        var count = new AtomicInteger();
        var model = new EmbeddingModel(local.identity(), 64, 1, texts -> {
            if (count.incrementAndGet() == 2) throw new IOException("injected second-batch failure");
            return local.embed(texts);
        });
        var splitter = Splitters.recursive(3);
        try (var index = RagIndex.open(root, "tenant", model, MemoryVectors::new)) {
            assertThrows(OverlappingFileLockException.class,
                    () -> RagIndex.open(root, "tenant", model, MemoryVectors::new));
            assertThrows(IOException.class, () -> index.put("../a", 1, "abcdef", splitter));
            assertThrows(IllegalStateException.class, () -> index.nearest("abc", 2));
        }
        try (var index = RagIndex.open(root, "tenant", model, MemoryVectors::new)) {
            assertEquals(2, index.nearest("abc", 2).size());
            assertFalse(index.put("../a", 1, "abcdef", splitter));
            assertThrows(IllegalArgumentException.class, () -> index.put("../a", 1, "xyz", splitter));
            assertTrue(index.put("../a", 2, "xyz", splitter));
            assertEquals(1, index.nearest("abc", 2).size());
            assertTrue(index.delete("../a", 3));
        }
        try (var index = RagIndex.open(root, "tenant", model, MemoryVectors::new)) {
            assertTrue(index.nearest("xyz", 1).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> index.put("../a", 2, "xyz", splitter));
        }
        assertThrows(IOException.class, () -> RagIndex.open(root, "other", model, MemoryVectors::new));
        assertThrows(IOException.class, () -> RagIndex.open(root, "tenant", EmbeddingModel.characterNgrams(65),
                MemoryVectors::new));
    }
}
