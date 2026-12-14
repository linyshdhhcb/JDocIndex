package dev.docindex.rag;

import java.util.*;

/** One bounded cache per tenant and encoder binding. Dropping the binding drops its entries. */
public final class EmbeddingCache {
    private final Map<String, List<Float>> entries = new LinkedHashMap<>(16, .75f, true);
    private final EmbeddingModel cached;
    private long generation;

    public EmbeddingCache(String tenant, EmbeddingModel model, int capacity) {
        if (tenant.isBlank() || capacity < 1) throw new IllegalArgumentException("cache scope");
        cached = new EmbeddingModel(model.identity(), model.dimensions(), model.batchSize(), input -> {
            var batch = new LinkedHashMap<String, List<Float>>();
            long start;
            synchronized (entries) {
                start = generation;
                for (String text : input) batch.put(text, entries.get(text));
            }
            var missing = batch.keySet().stream().filter(k -> batch.get(k) == null).toList();
            if (!missing.isEmpty()) {
                var vectors = model.embed(missing);
                synchronized (entries) {
                    for (int i = 0; i < missing.size(); i++) {
                        batch.put(missing.get(i), vectors.get(i));
                        if (generation == start) entries.put(missing.get(i), vectors.get(i));
                        while (entries.size() > capacity) entries.remove(entries.keySet().iterator().next());
                    }
                }
            }
            return input.stream().map(batch::get).toList();
        });
    }
    public EmbeddingModel model() { return cached; }
    public void invalidate() { synchronized (entries) { generation++; entries.clear(); } }
}
