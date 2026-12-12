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
