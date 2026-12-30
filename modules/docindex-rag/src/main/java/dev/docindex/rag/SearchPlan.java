package dev.docindex.rag;

import java.io.IOException;
import java.util.*;
import java.util.function.*;
import static dev.docindex.rag.Retrieval.*;

/** Exact, filtered candidate lanes built from a single authorized snapshot. */
public record SearchPlan(int limit, int window, double relevance, boolean distinctSources,
                         double duplicateThreshold, int neighbors) {
    public SearchPlan {
        if (limit < 1 || limit > window || window > 1000 || !(relevance >= 0 && relevance <= 1)
                || !(duplicateThreshold > 0 && duplicateThreshold <= 1) || neighbors < 0 || neighbors > 10)
            throw new IllegalArgumentException("search bounds");
    }

    public record Contribution(String query, int lane, int rank, double rrf) {}
    public record Result(Hit hit, List<Contribution> trace, List<Passage> context) {
        public String parent() { return hit.passage().context(); }
    }

    public List<Result> search(Collection<Passage> snapshot, Predicate<Passage> filter,
                               String query, List<String> expansions,
                               Function<List<Passage>, List<Lane>> factory, Reranker reranker)
            throws IOException, InterruptedException {
        return search(snapshot, filter, query, expansions, factory, reranker, false);
    }

    /** Fusion already collapses duplicate IDs. Keep distinct locations, even when their terms are identical. */
    public List<Result> byIdentity(Collection<Passage> snapshot, String query, List<Lane> lanes)
            throws IOException, InterruptedException {
        return search(snapshot, ignored -> true, query, List.of(), ignored -> lanes, null, true);
    }

    private List<Result> search(Collection<Passage> snapshot, Predicate<Passage> filter, String query,
                                List<String> expansions, Function<List<Passage>, List<Lane>> factory,
                                Reranker reranker, boolean identityOnly) throws IOException, InterruptedException {
        var queries = new LinkedHashSet<>(List.of(query));
        queries.addAll(expansions);
        if (queries.size() > 8 || queries.stream().anyMatch(q -> q.isBlank() || q.length() > 8192))
            throw new IllegalArgumentException("query bounds");
        var eligible = snapshot.stream().filter(filter).toList();
        if (eligible.isEmpty()) return List.of();
        var allowed = new HashMap<UUID, Passage>();
        for (var p : eligible)
            if (allowed.put(p.id(), p) != null) throw new IllegalArgumentException("duplicate id");
        var lanes = List.copyOf(factory.apply(eligible));
        if (lanes.isEmpty() || lanes.size() > 16 / queries.size()) throw new IllegalArgumentException("lane count");
        var trace = new HashMap<UUID, List<Contribution>>();
        var combined = new ArrayList<Lane>();
        double total = lanes.stream().mapToDouble(Lane::weight).sum() * queries.size();
        for (var q : queries) for (var lane : lanes) {
            int index = combined.size() % lanes.size();
            combined.add(new Lane(lane.weight(), (ignored, k) -> {
                var matches = lane.retriever().retrieve(q, k);
                var seen = new HashSet<UUID>();
                for (var m : matches) if (allowed.containsKey(m.id()) && seen.add(m.id())) {
                    double contribution = lane.weight() * 61 / (60 + seen.size()) / total;
                    trace.computeIfAbsent(m.id(), key -> new ArrayList<>())
                            .add(new Contribution(q, index, seen.size(), contribution));
                }
                return matches;
            }));
        }
        var pool = new ArrayList<>(Retrieval.fuse(query, window, window, allowed, combined, reranker));
        if (identityOnly) {
            return pool.stream().limit(limit).map(hit -> new Result(hit,
                    List.copyOf(trace.get(hit.passage().id())), List.of(hit.passage()))).toList();
        }
        var tokens = new HashMap<UUID, Set<String>>();
        var penalty = new HashMap<UUID, Double>();
        for (var h : pool) tokens.put(h.passage().id(), Set.copyOf(Bm25.tokens(h.passage().text())));
        record SourceRevision(String source, long revision) {}
        var groups = new HashMap<SourceRevision, List<Passage>>();
        var positions = new HashMap<UUID, Integer>();
        if (neighbors > 0) {
            for (var hit : pool) {
                var p = hit.passage();
                groups.computeIfAbsent(new SourceRevision(p.source(), p.revision()), key -> new ArrayList<>());
            }
            for (var p : eligible) {
                var group = groups.get(new SourceRevision(p.source(), p.revision()));
                if (group != null) group.add(p);
            }
            for (var group : groups.values()) {
                group.sort(Comparator.comparingInt(o -> o.span().start()));
                for (int i = 0; i < group.size(); i++) positions.put(group.get(i).id(), i);
            }
        }
        var output = new ArrayList<Result>();
        while (!pool.isEmpty() && output.size() < limit) {
            Hit chosen = Collections.max(pool, Comparator.comparingDouble(h -> relevance * h.score()
                    - (1 - relevance) * penalty.getOrDefault(h.passage().id(), 0d)));
            var p = chosen.passage();
            var group = neighbors == 0 ? List.of(p) : groups.get(new SourceRevision(p.source(), p.revision()));
            int pos = neighbors == 0 ? 0 : positions.get(p.id());
            output.add(new Result(chosen, List.copyOf(trace.get(p.id())), List.copyOf(group.subList(
                    Math.max(0, pos - neighbors), Math.min(group.size(), pos + neighbors + 1)))));
            pool.removeIf(h -> {
                var other = h.passage();
                if (other.id().equals(p.id()) || distinctSources && other.source().equals(p.source())) return true;
                if (relevance == 1 && !other.source().equals(p.source())) return false;
                var a = tokens.get(p.id());
                var b = tokens.get(other.id());
                var small = a.size() < b.size() ? a : b;
                var large = small == a ? b : a;
                int common = 0;
                for (var token : small) if (large.contains(token)) common++;
                double similarity = common / (double) Math.max(1L, a.size() + b.size() - common);
                penalty.merge(other.id(), similarity, Math::max);
                return similarity >= duplicateThreshold && other.source().equals(p.source());
            });
        }
        return List.copyOf(output);
    }
}
