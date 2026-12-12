package dev.docindex.rag;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;

/** Exact cosine with O(k) working memory, for single-process catalogs. */
public final class MemoryVectors implements VectorStore {
    private static final Comparator<Match> ORDER = Comparator.comparingDouble(Match::similarity)
            .reversed().thenComparing(Match::id);
    private final Map<UUID, List<Float>> vectors = new HashMap<>();
    private final int dimensions;

    public MemoryVectors(String collection, int dimensions) {
        this.dimensions = dimensions;
    }

    @Override public boolean persistent() { return false; }

    @Override public synchronized void upsert(List<Point> points) {
        for (var point : points) {
            if (point.vector().size() != dimensions) throw new IllegalArgumentException("dimension mismatch");
            vectors.put(point.id(), point.vector());
        }
    }

    @Override public synchronized void delete(List<UUID> ids) {
        ids.forEach(vectors::remove);
    }

    @Override public synchronized List<Match> search(List<Float> query, int limit) {
        if (limit < 1) throw new IllegalArgumentException("positive limit required");
        var top = new PriorityQueue<>(ORDER.reversed());
        vectors.forEach((id, vector) -> {
            top.add(new Match(id, EmbeddingModel.cosine(query, vector)));
            if (top.size() > limit) top.remove();
        });
        return top.stream().sorted(ORDER).toList();
    }
}
