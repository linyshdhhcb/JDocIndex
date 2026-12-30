package dev.docindex.rag;

import java.io.IOException;
import java.util.*;

/** ID-only candidate lanes. Resolve against a single authorized snapshot before reranking. */
public final class Retrieval {
    private Retrieval() {}

    public record Hit(Passage passage, double score) {
        public Hit {
            Objects.requireNonNull(passage);
            if (!Double.isFinite(score)) throw new IllegalArgumentException("non-finite score");
        }
    }

    @FunctionalInterface public interface Retriever {
        List<VectorStore.Match> retrieve(String query, int window) throws IOException, InterruptedException;
    }

    public record Lane(double weight, Retriever retriever) {
        public Lane {
            Objects.requireNonNull(retriever);
            if (!Double.isFinite(weight) || weight <= 0 || weight > 1e6) throw new IllegalArgumentException("weight");
        }
    }

    /** Return exactly one score in [0,1] per candidate in input order. */
    @FunctionalInterface public interface Reranker {
        List<Double> score(String query, List<Hit> candidates) throws IOException, InterruptedException;
    }

    /** A complete reply was received, but its indexed scores cannot be used. */
    public static final class InvalidScores extends IOException {
        public InvalidScores() { super("invalid rerank response"); }
    }

    public static Reranker phraseBoost(double weight) {
        if (!(weight >= 0 && weight <= 1)) throw new IllegalArgumentException("phrase weight");
        return (query, hits) -> {
            String needle = query.strip().toLowerCase(Locale.ROOT);
            return hits.stream().map(h -> (1 - weight) * h.score
                    + (h.passage.text().toLowerCase(Locale.ROOT).contains(needle) ? weight : 0)).toList();
        };
    }

    private static final Comparator<Hit> ORDER = Comparator.comparingDouble(Hit::score).reversed()
            .thenComparing(h -> h.passage.source()).thenComparingInt(h -> h.passage.span().start())
            .thenComparing(h -> h.passage.id());

    /** Weighted RRF (k=60), normalized by the maximum possible score. */
    public static List<Hit> fuse(String query, int limit, int window, Map<UUID, Passage> allowed,
                                 List<Lane> lanes, Reranker reranker) throws IOException, InterruptedException {
        if (query.isBlank() || query.length() > 8192 || limit < 1 || limit > window || window > 1000
                || lanes.isEmpty() || lanes.size() > 16) throw new IllegalArgumentException("invalid retrieval bounds");
        var totals = new HashMap<UUID, Double>();
        double sum = 0;
        for (var lane : List.copyOf(lanes)) {
            sum += lane.weight;
            var seen = new HashSet<UUID>();
            var matches = lane.retriever.retrieve(query, window);
            if (matches.size() > window) throw new IOException("retriever exceeded candidate window");
            for (var match : matches) {
                if (allowed.containsKey(match.id()) && seen.add(match.id())) {
                    totals.merge(match.id(), lane.weight * 61 / (60 + seen.size()), Double::sum);
                }
            }
        }
        double denominator = sum;
        var hits = totals.entrySet().stream().map(e -> new Hit(allowed.get(e.getKey()),
                Math.min(1, e.getValue() / denominator))).sorted(ORDER).limit(window).toList();
        if (reranker != null && !hits.isEmpty()) {
            var scores = reranker.score(query, hits);
            if (scores == null || scores.size() != hits.size()) throw new IOException("rerank count mismatch");
            var ranked = new ArrayList<Hit>();
            for (int i = 0; i < scores.size(); i++) {
                var score = scores.get(i);
                if (score == null || !(score >= 0 && score <= 1)) throw new IOException("invalid rerank score");
                ranked.add(new Hit(hits.get(i).passage, score));
            }
            ranked.sort(ORDER);
            hits = ranked;
        }
        return List.copyOf(hits.subList(0, Math.min(limit, hits.size())));
    }
}
