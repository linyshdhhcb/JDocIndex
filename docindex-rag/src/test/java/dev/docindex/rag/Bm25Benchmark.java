package dev.docindex.rag;

import java.util.*;

/** Reproducible smoke measurement, not a production latency target. */
public final class Bm25Benchmark {
    public static void main(String[] args) {
        var passages = new ArrayList<Passage>();
        for (int i = 0; i < 10000; i++) {
            String text = "Java 手册 索引 chapter" + i + " topic" + (i % 100);
            passages.add(new Passage(new UUID(0, i), "doc" + i, 1, new ChunkStrategy.Span(0, text.length()), text));
        }
        long start = System.nanoTime();
        var bm = new Bm25(passages);
        long built = System.nanoTime() - start;
        long[] times = new long[500];
        int hits = 0;
        for (int i = -100; i < times.length; i++) {
            int key = Math.floorMod(i * 31, passages.size());
            String query = "索引 topic" + key % 100 + " chapter" + key;
            long t = System.nanoTime();
            var result = bm.retrieve(query, 10);
            if (i >= 0) {
                times[i] = System.nanoTime() - t;
                if (result.getFirst().id().equals(passages.get(key).id())) hits++;
            }
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT, "docs=10000 build_ms=%.2f hits@1=%d/500 p50_ms=%.3f p95_ms=%.3f%n",
                built / 1e6, hits, times[249] / 1e6, times[474] / 1e6);
        if (hits != times.length) throw new AssertionError("unexpected top hit");
    }
}
