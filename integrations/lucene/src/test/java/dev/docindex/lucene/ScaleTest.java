package dev.docindex.lucene;
import org.junit.jupiter.api.Test;
import dev.docindex.rag.*;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import org.h2.jdbcx.JdbcConnectionPool;
import java.nio.file.*;
import java.util.*;

class ScaleTest {
    static final int DIM = Integer.getInteger("rag.scale.dim", 64);
    static List<Float> vector(String input) {
        return vector(input, DIM);
    }

    static List<Float> vector(String input, int dimensions) {
        var random = new SplittableRandom(Long.parseLong(input));
        var values = new ArrayList<Float>();
        for (int i = 0; i < dimensions; i++) values.add(random.nextFloat(-1, 1));
        return values;
    }

    @FunctionalInterface
    interface RunQuery {
        int size(String query) throws Exception;
    }

    // Keep the cold path observable. Never reuse measured IDs or skip the exact reference.
    static void prime(RunQuery exact, RunQuery ann) throws Exception {
        if (!Boolean.getBoolean("rag.scale.steady")) return;
        for (var query : List.of(exact, ann)) {
            long first = System.nanoTime();
            if (query.size("40000000") != 10) throw new AssertionError("cold lookup failed");
            System.out.printf("first %s %.2f ms%n", query == exact ? "exact" : "graph",
                    (System.nanoTime() - first) / 1e6);
        }
        for (int i = 1; i <= 64; i++) {
            if (exact.size(Integer.toString(40000000 + i)) != 10) throw new AssertionError();
        }
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            var queries = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 1; i <= 512; i++) {
                String id = Integer.toString(50000000 + i);
                queries.add(pool.submit(() -> ann.size(id)));
            }
            for (var query : queries) if (query.get() != 10) throw new AssertionError();
        }
        System.out.println("steady mode: 64 exact and 512 graph warmup requests");
    }

    @Test void comparesAgainstExactCatalog() throws Exception {
        Path root = Files.createTempDirectory("jdi-scale");
        var pool = JdbcConnectionPool.create("jdbc:h2:file:" + root.resolve("db"), "sa", "");
        try {
            JdbcRagIndex.install(pool);
            var model = new EmbeddingModel("random" + DIM, DIM, 64, inputs -> inputs.stream().map(ScaleTest::vector).toList());
            var index = new JdbcRagIndex(pool, "a", "docs", model, (t,c,s,a) -> true);
            var replica = new JdbcRagIndex(pool, "a", "docs", model, (t,c,s,a) -> true);
            try (var empty = LiveLuceneIndex.rag(pool, replica, root.resolve("empty"))) {
                empty.refreshForQuery();
                if (empty.generation() != null) throw new AssertionError("unexpected generation");
            }
            var split = Splitters.recursive(8);
            for (int i = 0; i < 100; i++) {
                var text = new StringBuilder();
                for (int j = 0; j < 1000; j++) text.append(10000000 + i * 1000 + j);
                index.put("doc" + i, 1, text.toString(), split);
            }
            System.out.println("inserted 100000");
            var path = root.resolve("ann");
            try (var ann = LiveLuceneIndex.rag(pool, index, path)) {
                ann.refresh();
                var fast = replica.accelerated(ann);
                var denied = new JdbcRagIndex(pool, "a", "docs", model, (t,c,s,a) -> s.isEmpty());
                if (!denied.accelerated(ann).search("10000000", 10).isEmpty()) throw new AssertionError();
                try {
                    new JdbcRagIndex(pool, "b", "docs", model, (t,c,s,a) -> true).accelerated(ann);
                    throw new AssertionError();
                } catch (IllegalArgumentException expected) {}
                dev.docindex.rag.jdbc.JdbcRagKeys.install(pool);
                var keys = new dev.docindex.rag.jdbc.JdbcRagKeys(pool, model);
                var grant = keys.issue("a", "docs", new dev.docindex.rag.jdbc.JdbcRagKeys.Policy(
                        Set.of(JdbcRagIndex.Action.SEARCH, JdbcRagIndex.Action.QUERY), Map.of()),
                        java.time.Instant.now().plusSeconds(3600));
                var authorized = keys.authenticate(grant.token());
                prime(q -> authorized.search(q, 10).size(), q -> fast.search(q, 10).size());
                var exact = new long[30];
                var approx = new long[30];
                int hits = 0;
                for (int i = 0; i < exact.length; i++) {
                    String query = Integer.toString(20000000 + i);
                    long start = System.nanoTime();
                    var truth = authorized.search(query, 10);
                    exact[i] = System.nanoTime() - start;
                    start = System.nanoTime();
                    var result = fast.search(query, 10);
                    approx[i] = System.nanoTime() - start;
                    hits += result.stream().filter(truth::contains).count();
                }
                for (var times : List.of(exact, approx)) {
                    Arrays.sort(times);
                    System.out.printf("p50 %.2f p95 %.2f ms%n", times[14]/1e6, times[28]/1e6);
                }
                System.out.println("recall " + hits + "/300");
                keys.revoke(grant.id());
                org.junit.jupiter.api.Assertions.assertThrows(SecurityException.class, () -> authorized.search("20000000", 10));
                if (hits < 270) throw new AssertionError();
                long started = System.nanoTime();
                var latencies = new long[240];
                try (var executor = java.util.concurrent.Executors.newFixedThreadPool(8)) {
                    var tasks = new ArrayList<java.util.concurrent.Future<?>>();
                    for (int i = 0; i < latencies.length; i++) {
                        int slot = i;
                        tasks.add(executor.submit(() -> {
                            long before = System.nanoTime();
                            var result = fast.search(Integer.toString(20000000 + slot), 10);
                            if (result.size() != 10) throw new AssertionError();
                            latencies[slot] = System.nanoTime() - before;
                            return null;
                        }));
                    }
                    for (var task : tasks) task.get();
                }
                Arrays.sort(latencies);
                System.out.printf("8 threads %.1f qps p95 %.2f ms%n",
                        latencies.length * 1e9 / (System.nanoTime() - started), latencies[227]/1e6);
                index.put("fresh", 1, "30000000", split);
                if (!fast.search("30000000", 1).getFirst().passage().source().equals("fresh"))
                    throw new AssertionError();
                ann.refresh();
                if (ann.indexedChunks() != 100001) throw new AssertionError("unexpected reindex");
                index.delete("fresh", 2);
                if (!fast.search("30000000", 1).equals(index.search("30000000", 1))) throw new AssertionError();
                System.out.println("PASS");
            }
        } finally {
            pool.dispose();
            try (var files = Files.walk(root)) {
                for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }
}
