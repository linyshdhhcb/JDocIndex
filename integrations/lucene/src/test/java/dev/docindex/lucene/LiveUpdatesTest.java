package dev.docindex.lucene;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class LiveUpdatesTest {
    @Test void residentAndDiskGraphsAgreeAcrossThreads(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        String property = "docindex.lucene.resident.mib";
        String original = System.getProperty(property);
        try {
            JdbcRagIndex.install(db);
            var model = new EmbeddingModel("random64", 64, 64,
                    inputs -> inputs.stream().map(value -> ScaleTest.vector(value, 64)).toList());
            var index = new JdbcRagIndex(db, "tenant", "docs", model, (t,c,s,a) -> true);
            var text = new StringBuilder();
            for (int i = 0; i < 1200; i++) text.append(10000000 + i);
            index.put("source", 1, text.toString(), Splitters.recursive(8));
            LuceneProjection.build(db, index.scopeId(), root.resolve("ann"));
            System.setProperty(property, "0");
            try (var disk = new LuceneProjection(root.resolve("ann"))) {
                System.setProperty(property, "1");
                try (var resident = new LuceneProjection(root.resolve("ann"));
                     var workers = Executors.newFixedThreadPool(4)) {
                    var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
                    for (int i = 0; i < 24; i++) {
                        var vector = ScaleTest.vector(Integer.toString(i), 64);
                        futures.add(workers.submit(() -> {
                            assertEquals(disk.nearest(vector, 10), resident.nearest(vector, 10));
                            return null;
                        }));
                    }
                    for (var future : futures) future.get();
                }
            }
        } finally {
            if (original == null) System.clearProperty(property);
            else System.setProperty(property, original);
            db.dispose();
        }
    }

    @Test void delta(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        try {
            JdbcRagIndex.install(db);
            var index = new JdbcRagIndex(db, "tenant", "docs", EmbeddingModel.characterNgrams(64), (t,c,s,a) -> true);
            var split = Splitters.recursive(4);
            try (var live = LiveLuceneIndex.rag(db, index, root)) {
                int rev = 0;
                for (var text : java.util.List.of("aaaabbbbcccc", "aaaaddddcccc", "aaaadddd", "ddddaaaa")) {
                    index.put("pump", ++rev, text, split);
                    live.refresh();
                    assertEquals(new int[]{3,4,4,6}[rev-1], live.indexedChunks());
                    assertEquals(text.length()/4, live.nearest(EmbeddingModel.characterNgrams(64).embed(java.util.List.of(text)).getFirst(), 8).size());
                }
            }
        } finally { db.dispose(); }
    }

    @Test void concurrentReplacements(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        try {
            JdbcRagIndex.install(db);
            var model = EmbeddingModel.characterNgrams(64);
            var writer = new JdbcRagIndex(db, "tenant", "docs", model, (t, c, s, a) -> true);
            var reader = new JdbcRagIndex(db, "tenant", "docs", model, (t, c, s, a) -> true);
            var splitter = Splitters.recursive(128);
            var revision = new AtomicInteger(1);
            int updates = Integer.getInteger("rag.live.updates", 64);
            assertTrue(updates > 0);
            writer.put("pump", 1, "Pressure 1", splitter);
            try (var live = LiveLuceneIndex.rag(db, reader, root.resolve("index"));
                 var workers = Executors.newFixedThreadPool(4)) {
                live.refresh();
                var fast = reader.accelerated(live);
                long start = System.nanoTime();
                for (int round = 1; round <= updates; round++) {
                    var reads = new java.util.ArrayList<java.util.concurrent.Future<?>>();
                    for (int worker = 0; worker < 4; worker++) {
                        reads.add(workers.submit(() -> {
                            int before = revision.get();
                            var hits = fast.search("Pressure", 1);
                            assertEquals(1, hits.size());
                            var hit = hits.getFirst().passage();
                            assertTrue(hit.revision() >= before);
                            assertEquals("Pressure " + hit.revision(), hit.text());
                            return null;
                        }));
                    }
                    int next = round + 1;
                    assertTrue(writer.put("pump", next, "Pressure " + next, splitter));
                    revision.set(next);
                    for (var read : reads) read.get();
                    assertEquals(next, fast.search("Pressure", 1).getFirst().passage().revision());
                }
                live.refresh();
                try (var connection = db.getConnection()) {
                    assertEquals(JdbcRagIndex.generation(connection, reader.scopeId()), live.generation());
                }
                System.out.printf("live replacements=%d reads=%d seconds=%.2f%n",
                        updates, 5 * updates, (System.nanoTime() - start) / 1e9);
            }
        } finally {
            db.dispose();
        }
    }
}
