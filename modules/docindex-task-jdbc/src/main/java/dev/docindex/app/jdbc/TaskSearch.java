package dev.docindex.app.jdbc;

import dev.docindex.rag.*;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex.Action;

import java.io.IOException;
import java.util.*;
import java.util.function.Function;

/** Exact, bounded multi-lane search over a single active and authorized task snapshot. */
public final class TaskSearch {
    private TaskSearch() {}

    public static final class SnapshotMismatch extends IOException {
        public SnapshotMismatch() { super("SNAPSHOT_MISMATCH"); }
    }

    /** One admitted request, never a cross-request cache. Scope checks still run before every batch. */
    public static final class QueryEncoding implements AutoCloseable {
        private final long deadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
        private String request;
        private String query;
        private List<Float> vector;
        private boolean closed;

        public synchronized void bind(String requestFingerprint) throws SnapshotMismatch {
            if (closed || deadline - System.nanoTime() <= 0 || requestFingerprint == null
                    || !requestFingerprint.matches("[0-9a-f]{64}")
                    || request != null && !request.equals(requestFingerprint)) {
                close();
                throw new SnapshotMismatch();
            }
            request = requestFingerprint;
        }

        synchronized EmbeddingModel forQuery(EmbeddingModel model, String scope, String principal,
                                             String profile, String text) throws IOException, InterruptedException {
            bind(request);
            String key = dev.docindex.task.TaskHashes.hash(scope, principal, profile, model.identity(),
                    Integer.toString(model.dimensions()), text);
            if (query != null && !key.equals(query)) {
                close();
                throw new SnapshotMismatch();
            }
            if (vector == null) {
                vector = model.embed(List.of(dev.docindex.api.EmbeddingText.query(text))).getFirst();
                query = key;
                bind(request);
            }
            return new EmbeddingModel(model.identity(), model.dimensions(), 1, inputs -> {
                synchronized (this) {
                    bind(request);
                    if (inputs.size() != 1 || !inputs.getFirst().equals(text)) throw new SnapshotMismatch();
                    return List.of(vector);
                }
            });
        }

        @Override public synchronized void close() {
            closed = true;
            request = query = null;
            vector = null;
        }
    }

    /** Server-side authorization is always checked separately, including for keys that yield no hit. */
    public record Manifest(String profileHash, Map<String, Long> generations) {
        public Manifest {
            if (profileHash == null || !profileHash.matches("[a-f0-9]{64}") || generations == null
                    || generations.isEmpty() || generations.size() > 4096) throw new IllegalArgumentException("invalid scope");
            var ordered = new TreeMap<String, Long>();
            generations.forEach((source, generation) -> {
                if (source == null || source.isBlank() || source.length() > 256 || generation == null || generation < 1
                        || !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(source)) {
                    throw new IllegalArgumentException("invalid source generation");
                }
                ordered.put(source, generation);
            });
            generations = Collections.unmodifiableMap(ordered);
        }

        public String digest() {
            var fields = new ArrayList<String>(2 * generations.size());
            generations.forEach((key, value) -> {
                fields.add(key);
                fields.add(value.toString());
            });
            return dev.docindex.task.TaskHashes.hash(fields.toArray(String[]::new));
        }
    }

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

    static UUID key(String source, long generation, int ordinal) {
        return UUID.nameUUIDFromBytes((source + "\0" + generation + "\0" + ordinal)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public static final class Snapshot {
        private final List<Passage> passages = new ArrayList<>();
        private final Map<UUID, Chunk> hits = new HashMap<>();
        private final Map<UUID, List<Float>> vectors = new HashMap<>();
        private final JdbcRagKeys.Policy access;
        static final long MAX_BYTES = 128L << 20;
        static final int MAX_CHUNKS = 100000;
        private long remaining;
        public Snapshot(JdbcRagKeys.Policy policy) { this(policy, MAX_BYTES); }
        Snapshot(JdbcRagKeys.Policy policy, long budget) { access = policy; remaining = budget; }
        public boolean allows(String source) { return access == null || access.permits(source, Action.JOB_SEARCH); }

        void charge(long bytes) throws IOException {
            remaining -= bytes;
            if (remaining < 0) throw new IOException("Search snapshot too large");
        }

        public void add(Chunk hit, List<Float> vector) throws IOException {
            if (!allows(hit.sourceKey())) throw new SecurityException("source denied");
            charge(512L + 2L * (hit.content().length() + hit.provenanceJson().length()) + 24L * vector.size());
            if (passages.size() >= MAX_CHUNKS) throw new IOException("Search snapshot too large");
            var id = key(hit.sourceKey(), hit.generation(), hit.ordinal());
            if (hits.put(id, hit) != null) throw new IOException("Duplicate chunk");
            passages.add(new Passage(id, hit.sourceKey(), hit.generation(),
                    new ChunkStrategy.Span(0, hit.content().length()), hit.content()));
            vectors.put(id, vector);
        }

        public List<Result> rank(String query, Options options, EmbeddingModel model, Retrieval.Reranker reranker)
                throws IOException, InterruptedException {
            return rankWith(query, options, eligible -> {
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
            }, reranker);
        }

        List<Result> rankWith(String query, Options options, Function<List<Passage>, List<Retrieval.Lane>> factory,
                          Retrieval.Reranker reranker) throws IOException, InterruptedException {
            Retrieval.Reranker timed = reranker == null ? null : (text, hits) -> {
                try (var sample = dev.docindex.core.parser.StageTimer.RERANK.start()) {
                    return reranker.score(text, hits);
                }
            };
            var ranked = options.plan.search(passages, ignored -> true, query, options.expansions, factory, timed);
            return project(ranked);
        }

        List<Result> byIdentity(String query, Options options, List<Retrieval.Lane> lanes)
                throws IOException, InterruptedException {
            return project(options.plan().byIdentity(passages, query, lanes));
        }

        private List<Result> project(List<SearchPlan.Result> ranked) {
            return ranked.stream().map(row -> new Result(hits.get(row.hit().passage().id()), row.hit().score(),
                    row.trace(), row.context().stream().map(p -> hits.get(p.id())).toList())).toList();
        }
    }
}
