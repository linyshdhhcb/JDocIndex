package dev.docindex.rag.adapters;

import dev.docindex.rag.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class StabilityTest {
    private static Passage latest(RagIndex index) throws Exception {
        var hits = index.search("revision", 2, 2, 2, 1, List.of(), null);
        assertEquals(1, hits.size());
        var passage = hits.getFirst().passage();
        assertEquals("revision " + passage.revision(), passage.text());
        return passage;
    }

    @Test void concurrentReadAndRestart(@TempDir Path dir) throws Exception {
        long seconds = Long.getLong("jdi.endurance.seconds", 2L);
        if (seconds < 1) throw new IllegalArgumentException("Duration must be positive");
        long duration = Duration.ofSeconds(seconds).toNanos();
        long period = Duration.ofSeconds(seconds > 120 ? 60 : 1).toNanos();
        long start = System.nanoTime();
        long revision = 0, reads = 0;
        int cycles = 0;
        var model = EmbeddingModel.characterNgrams(128);
        do {
            long epoch = System.nanoTime();
            try (var index = RagIndex.open(dir, "restart", model, MemoryVectors::new);
                 var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                if (revision > 0) assertEquals(revision, latest(index).revision());
                else index.put("sample", ++revision, "revision 1", s -> List.of(new ChunkStrategy.Span(0, s.length())));
                long floor = revision;
                var stop = new AtomicBoolean();
                var readers = java.util.stream.IntStream.range(0, 2).mapToObj(i -> pool.submit(() -> {
                    long previous = floor, count = 0;
                    do {
                        long seen = latest(index).revision();
                        assertTrue(seen >= previous);
                        previous = seen;
                        count++;
                        Thread.sleep(40);
                    } while (!stop.get());
                    return count;
                })).toList();
                try {
                    do {
                        String text = "revision " + ++revision;
                        assertTrue(index.put("sample", revision, text, s -> List.of(new ChunkStrategy.Span(0, s.length()))));
                        assertEquals(revision, latest(index).revision());
                        assertEquals(1, index.stats().passages());
                        assertFalse(index.stats().pending());
                        Thread.sleep(90);
                    } while (System.nanoTime() - epoch < period && System.nanoTime() - start < duration);
                } finally { stop.set(true); }
                for (var reader : readers) reads += reader.get();
            }
            var memory = Runtime.getRuntime();
            System.out.printf("elapsedMs=%d cycles=%d revisions=%d concurrentReads=%d heapBytes=%d%n",
                    (System.nanoTime() - start) / 1000000, ++cycles, revision, reads,
                    memory.totalMemory() - memory.freeMemory());
        } while (System.nanoTime() - start < duration);
        try (var index = RagIndex.open(dir, "restart", model, MemoryVectors::new)) {
            assertEquals(revision, latest(index).revision());
        }
    }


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
