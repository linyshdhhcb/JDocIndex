import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.adapters.JdbcRagIndex;
import org.h2.jdbcx.JdbcConnectionPool;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;

/** Synthetic document throughput and process restart test. No external database or documents. */
public class DocumentIngestBenchmark {
    private static final int SIZE = 100_000;
    private static final int CHECKPOINT = 50_000;

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            Path root = Files.createTempDirectory("jdi-docs-");
            String nonce = UUID.randomUUID().toString();
            Files.writeString(root.resolve("owner"), nonce);
            try {
                for (String phase : new String[]{"load", "resume"}) {
                    int status = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                            "-Xmx1g", "-cp", System.getProperty("java.class.path"),
                            DocumentIngestBenchmark.class.getName(), root.toString(), nonce, phase)
                            .inheritIO().start().waitFor();
                    if (status != (phase.equals("load") ? 42 : 0)) throw new AssertionError("Child exit " + status);
                }
            } finally {
                try (var paths = Files.walk(root)) {
                    for (var p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
                }
            }
            return;
        }
        Path root = Path.of(args[0]);
        if (!Files.readString(root.resolve("owner")).equals(args[1])) throw new IllegalArgumentException();
        boolean load = args[2].equals("load");
        long start = System.nanoTime();
        var pool = JdbcConnectionPool.create("jdbc:h2:file:" + root.resolve("bench")
                + ";WRITE_DELAY=0" + (load ? "" : ";IFEXISTS=TRUE"), "sa", args[1]);
        try {
            if (load) JdbcRagIndex.install(pool);
            var index = new JdbcRagIndex(pool, "tenant", "docs", EmbeddingModel.characterNgrams(128),
                    (tenant, collection, source, action) -> true);
            var split = Splitters.recursive(96);
            int previous = count(pool, "jdi_source_v1");
            if (previous > CHECKPOINT || load && previous != 0) throw new AssertionError();
            System.out.printf("phase=%s recovered=%d openMs=%d%n", args[2], previous, millis(start));
            long began = System.nanoTime();
            int writes = 0, expectedChunks = 0;
            for (int i = 0; i < (load ? CHECKPOINT : SIZE); i++) {
                String key = "source-" + i;
                String text = "Operating procedure for " + key + ". " +
                        "Inspect the intake filter before recording the inlet pressure. " +
                        "Archive the measurement with the original calibration certificate.";
                expectedChunks += split.split(text).size();
                if (index.put(key, 1, text, split)) writes++;
                if ((i + 1) % 10000 == 0) System.out.printf("processed=%d writes=%d elapsedMs=%d%n",
                        i + 1, writes, millis(began));
            }
            long elapsed = millis(began);
            if (writes + previous != (load ? CHECKPOINT : SIZE)) throw new AssertionError("Replay mismatch");
            long peak = ManagementFactory.getMemoryPoolMXBeans().stream()
                    .filter(p -> p.getType() == java.lang.management.MemoryType.HEAP)
                    .mapToLong(p -> p.getPeakUsage().getUsed()).sum();
            System.out.printf("phase=%s ms=%d sumHeapPoolPeaksMiB=%d databaseBytes=%d%n",
                    args[2], elapsed, peak >> 20, Files.size(root.resolve("bench.mv.db")));
            if (load) {
                System.out.flush();
                Runtime.getRuntime().halt(42);
            }
            int documents = count(pool, "jdi_source_v1");
            int chunks = count(pool, "jdi_chunk_v1");
            if (documents != SIZE || chunks != expectedChunks || previous != CHECKPOINT) throw new AssertionError(documents + "/" + chunks);
            System.out.printf("PASS documents=%d chunks=%d%n", documents, chunks);
        } finally {
            pool.dispose();
        }
    }

    private static int count(JdbcConnectionPool pool, String table) throws Exception {
        try (var c = pool.getConnection(); var s = c.createStatement();
             var rows = s.executeQuery("select count(*) from " + table)) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static long millis(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
