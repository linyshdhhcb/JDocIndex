package dev.docindex.app.jdbc;

import dev.docindex.rag.*;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex.Action;

import java.io.IOException;
import java.util.*;

/** Exact, bounded multi-lane search over a single active and authorized task snapshot. */
public final class TaskSearch {
    private TaskSearch() {}

    public record Filter(List<String> sources, long minimumGeneration, long maximumGeneration) {
        public Filter {
            sources = List.copyOf(sources);
            if (sources.size() > 100 || sources.stream().anyMatch(s -> s.isBlank() || s.length() > 512)
                    || minimumGeneration < 0 || maximumGeneration < minimumGeneration)
                throw new IllegalArgumentException("invalid task filter");
        }
        public static Filter all() { return new Filter(List.of(), 0, Long.MAX_VALUE); }

        public String condition(boolean postgres) {
            String source = postgres ? "s.source_key" : "h.src";
            String generation = postgres ? "k.generation" : "j.generation";
            return " AND " + generation + " BETWEEN ? AND ?" + (sources.isEmpty() ? ""
                    : " AND " + source + " IN (" + String.join(",", Collections.nCopies(sources.size(), "?")) + ")");
        }
        public void bind(java.sql.PreparedStatement s, int parameter) throws java.sql.SQLException {
            s.setLong(parameter++, minimumGeneration);
            s.setLong(parameter++, maximumGeneration);
            for (var source : sources) s.setString(parameter++, source);
        }
    }

    public record Options(SearchPlan plan, double lexical, double vector, List<String> expansions, Filter filter) {
        public Options(SearchPlan plan, double lexical, double vector, List<String> expansions) {
            this(plan, lexical, vector, expansions, Filter.all());
        }
        public Options {
            Objects.requireNonNull(plan);
            Objects.requireNonNull(filter);
            expansions = List.copyOf(expansions);
            if (!(lexical >= 0 && lexical <= 1000 && vector >= 0 && vector <= 1000 && lexical + vector > 0)
                    || plan.limit() > 100 || expansions.size() > 7) throw new IllegalArgumentException("search options");
        }
        public static Options hybrid(int limit) {
            return new Options(new SearchPlan(limit, Math.max(limit, 50), 1, false, 1, 0), 1, 1, List.of());
        }
    }

    public record Chunk(String chunkId, String sourceKey, long generation, int ordinal, String content, String provenanceJson) {}

    public record Result(Chunk hit, double score, List<SearchPlan.Contribution> trace, List<Chunk> context) {}

    public static final class Snapshot {
        private final List<Passage> passages = new ArrayList<>();
        private final Map<UUID, Chunk> hits = new HashMap<>();
        private final Map<UUID, List<Float>> vectors = new HashMap<>();
        private final JdbcRagKeys.Policy access;
        private long remaining = 128L << 20;
        public Snapshot(JdbcRagKeys.Policy policy) { access = policy; }
        public boolean allows(String source) { return access == null || access.permits(source, Action.JOB_SEARCH); }

        public void add(Chunk hit, List<Float> vector) throws IOException {
            if (!allows(hit.sourceKey())) throw new SecurityException("source denied");
            remaining -= 512L + 2L * (hit.content().length() + hit.provenanceJson().length()) + 24L * vector.size();
            if (remaining < 0 || passages.size() >= 100000) throw new IOException("Search snapshot too large");
            var id = UUID.nameUUIDFromBytes((hit.sourceKey() + "\0" + hit.generation() + "\0" + hit.ordinal())
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (hits.put(id, hit) != null) throw new IOException("Duplicate chunk");
            passages.add(new Passage(id, hit.sourceKey(), hit.generation(),
                    new ChunkStrategy.Span(0, hit.content().length()), hit.content()));
            vectors.put(id, vector);
        }

        public List<Result> rank(String query, Options options, EmbeddingModel model, Retrieval.Reranker reranker)
                throws IOException, InterruptedException {
            Retrieval.Reranker timed = reranker == null ? null : (text, hits) -> {
                try (var sample = dev.docindex.core.parser.StageTimer.RERANK.start()) {
                    return reranker.score(text, hits);
                }
            };
            var ranked = options.plan.search(passages, ignored -> true, query, options.expansions, eligible -> {
                var lanes = new ArrayList<Retrieval.Lane>();
                if (options.lexical > 0) lanes.add(new Retrieval.Lane(options.lexical, new Bm25(eligible)));
                if (options.vector > 0) lanes.add(new Retrieval.Lane(options.vector, (text, limit) -> {
                    var probe = model.embed(List.of(dev.docindex.api.EmbeddingText.query(text))).getFirst();
                    return eligible.stream().map(p -> new VectorStore.Match(p.id(),
                            EmbeddingModel.cosine(probe, vectors.get(p.id()))))
                            .sorted(Comparator.comparingDouble(VectorStore.Match::similarity).reversed()
                                    .thenComparing(VectorStore.Match::id)).limit(limit).toList();
                }));
                return lanes;
            }, timed);
            return ranked.stream().map(row -> new Result(hits.get(row.hit().passage().id()), row.hit().score(),
                    row.trace(), row.context().stream().map(p -> hits.get(p.id())).toList())).toList();
        }
    }
}
