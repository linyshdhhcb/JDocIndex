package dev.docindex.rag;

import java.io.IOException;
import java.text.Normalizer;
import java.util.*;
import java.util.function.Function;

/** Immutable inverted index. k1=1.2, b=0.75, positive Robertson IDF. */
public final class Bm25 implements Retrieval.Retriever {
    private record Posting(UUID id, int frequency, int length) {}
    private final Map<String, List<Posting>> postings = new HashMap<>();
    private final int count;
    private final double average;
    private final Function<String, List<String>> analyzer;

    public Bm25(Collection<Passage> passages) { this(passages, Bm25::tokens); }

    public Bm25(Collection<Passage> passages, Function<String, List<String>> analyzer) {
        this.analyzer = Objects.requireNonNull(analyzer);
        count = passages.size();
        long total = 0;
        var seen = new HashSet<UUID>();
        for (var passage : passages) {
            if (!seen.add(passage.id())) throw new IllegalArgumentException("duplicate passage");
            var terms = analyzer.apply(passage.text());
            total += terms.size();
            var frequencies = new HashMap<String, Integer>();
            for (var term : terms) frequencies.merge(term, 1, Integer::sum);
            frequencies.forEach((term, tf) -> postings.computeIfAbsent(term, _ -> new ArrayList<>())
                    .add(new Posting(passage.id(), tf, terms.size())));
        }
        average = count == 0 ? 0 : (double) total / count;
    }

    @Override public List<VectorStore.Match> retrieve(String query, int window) {
        if (window < 1 || window > 1000 || query.isBlank() || query.length() > 8192) {
            throw new IllegalArgumentException("invalid BM25 query");
        }
        return rank(postings, count, average, analyzer.apply(query), window);
    }

    /** A single-scan index for fixed queries. DF and average length still include every eligible document. */
    public static final class QueryIndex implements Retrieval.Retriever {
        private final Map<String, List<Posting>> postings = new HashMap<>();
        private long remaining;
        private int count;
        private long total;

        public QueryIndex(Collection<String> queries, long maxPostings) {
            if (maxPostings < 0 || queries.isEmpty() || queries.size() > 8
                    || queries.stream().anyMatch(q -> q.isBlank() || q.length() > 8192))
                throw new IllegalArgumentException("invalid BM25 query index bounds");
            for (var query : queries) for (var term : tokens(query)) {
                postings.computeIfAbsent(term, _ -> new ArrayList<>());
            }
            remaining = maxPostings;
        }

        public void add(UUID id, String text) throws IOException {
            var terms = tokens(text);
            count++;
            total += terms.size();
            var tf = new HashMap<String, Integer>();
            for (var term : terms) if (postings.containsKey(term)) tf.merge(term, 1, Integer::sum);
            remaining -= tf.size();
            if (remaining < 0) throw new IOException("BM25 query index too large");
            tf.forEach((term, frequency) -> postings.get(term).add(new Posting(id, frequency, terms.size())));
        }

        @Override public List<VectorStore.Match> retrieve(String query, int window) {
            if (query.isBlank() || query.length() > 8192) throw new IllegalArgumentException("invalid BM25 query");
            var terms = tokens(query);
            if (window < 1 || window > 1000 || !postings.keySet().containsAll(terms))
                throw new IllegalArgumentException("invalid BM25 query");
            return rank(postings, count, count == 0 ? 0 : (double) total / count, terms, window);
        }
    }

    private static List<VectorStore.Match> rank(Map<String, List<Posting>> postings, int count, double average,
                                                List<String> terms, int window) {
        var scores = new HashMap<UUID, Double>();
        for (String term : new LinkedHashSet<>(terms)) {
            var list = postings.get(term);
            if (list == null) continue;
            double idf = Math.log1p((count - list.size() + .5) / (list.size() + .5));
            for (var p : list) {
                double norm = 1.2 * (.25 + .75 * p.length / average);
                scores.merge(p.id, idf * 2.2 * p.frequency / (p.frequency + norm), Double::sum);
            }
        }
        var order = Comparator.comparingDouble(VectorStore.Match::similarity).reversed()
                .thenComparing(VectorStore.Match::id);
        var best = new PriorityQueue<>(order.reversed());
        scores.forEach((id, score) -> {
            best.add(new VectorStore.Match(id, score));
            if (best.size() > window) best.remove();
        });
        return best.stream().sorted(order).toList();
    }

    /** NFKC, case-folded words, Han unigrams and adjacent bigrams. */
    /** Expand a local lexical query once, without sending the glossary to an inference provider. */
    public static Function<String, String> glossary(Map<String, String> translations) {
        if (translations.size() > 4096) throw new IllegalArgumentException("glossary too large");
        var terms = new TreeMap<String, String>();
        translations.forEach((key, value) -> {
            if (key.isBlank() || key.length() > 128 || value.isBlank() || value.length() > 256)
                throw new IllegalArgumentException("invalid glossary entry");
            var normalized = Normalizer.normalize(key, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            if (terms.putIfAbsent(normalized, value) != null) throw new IllegalArgumentException("ambiguous term");
        });
        return query -> {
            if (query.isBlank() || query.length() > 8192) throw new IllegalArgumentException("invalid query");
            String normalized = Normalizer.normalize(query, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            var expanded = new StringBuilder(query);
            for (var entry : terms.entrySet()) {
                if (normalized.contains(entry.getKey()) && expanded.length() + 1 + entry.getValue().length() <= 8192)
                    expanded.append(' ').append(entry.getValue());
            }
            return expanded.toString();
        };
    }

    public static List<String> tokens(String value) {
        var text = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var terms = new ArrayList<String>();
        var word = new StringBuilder();
        String previous = null;
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            boolean han = Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
            if (han || !Character.isLetterOrDigit(c)) {
                if (!word.isEmpty()) {
                    terms.add(word.toString());
                    word.setLength(0);
                }
                if (han) {
                    String current = Character.toString(c);
                    terms.add(current);
                    if (previous != null) terms.add(previous + current);
                    previous = current;
                    continue;
                }
            } else word.appendCodePoint(c);
            previous = null;
        }
        if (!word.isEmpty()) terms.add(word.toString());
        return terms;
    }
}
