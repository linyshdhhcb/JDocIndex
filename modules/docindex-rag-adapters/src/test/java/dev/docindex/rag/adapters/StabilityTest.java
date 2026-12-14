package dev.docindex.rag.adapters;

import dev.docindex.rag.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

class StabilityTest {
    @Test void replaceAndRead(@TempDir Path dir) throws Exception {
        var memory = Runtime.getRuntime();
        long before = memory.totalMemory() - memory.freeMemory();
        long start = System.nanoTime();
        long duration = java.time.Duration.ofSeconds(Long.getLong("jdi.soak.seconds", 1)).toNanos();
        int revision = 0;
        try (var index = RagIndex.open(dir, "soak", EmbeddingModel.characterNgrams(128), MemoryVectors::new)) {
            do {
                String text = "revision " + ++revision;
                index.put("sample", revision, text, s -> List.of(new ChunkStrategy.Span(0, s.length())));
                assertEquals(text, index.search(text, 1, 1, 1, 1, List.of(), null).getFirst().passage().text());
            } while (System.nanoTime() - start < duration);
        } finally {
            System.out.printf("revisions=%d heapDeltaBytes=%d%n", revision,
                    memory.totalMemory() - memory.freeMemory() - before);
        }
    }
}
