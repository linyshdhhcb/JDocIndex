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
