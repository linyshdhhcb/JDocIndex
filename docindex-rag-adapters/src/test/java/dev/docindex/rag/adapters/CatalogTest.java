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
