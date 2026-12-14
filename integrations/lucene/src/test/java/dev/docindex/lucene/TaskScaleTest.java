package dev.docindex.lucene;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.app.JDocIndex;
import dev.docindex.app.jdbc.TaskSnapshot;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.JOB_QUERY;
import static org.junit.jupiter.api.Assertions.*;

class TaskScaleTest {
    private static final int SOURCES = Integer.getInteger("task.scale.sources", 100);
    private static final int CHUNKS = 100000 / SOURCES;

    // Bulk published rows isolate retrieval from parser and model throughput.
    private static void load(JdbcConnectionPool db) throws Exception {
        var json = new ObjectMapper();
        var scope = TaskSnapshot.scope("a", "docs");
        try (var c = db.getConnection();
             var job = c.prepareStatement("""
                     INSERT INTO jdi_job_v1(id,scope_id,src,generation,request_id,stage,completed,total)
                     VALUES(?,?,?,1,?,'PUBLISHED',?,?)
                     """);
             var head = c.prepareStatement("INSERT INTO jdi_head_v1 VALUES(?,?,1,?)");
             var entry = c.prepareStatement("""
                     INSERT INTO jdi_entry_v1(job_id,seq,chunk_json,embedding,provenance) VALUES(?,?,?,?,'{}')
                     """)) {
            c.setAutoCommit(false);
            assertTrue(SOURCES > 0 && SOURCES * CHUNKS == 100000);
            job.setInt(5, CHUNKS);
            job.setInt(6, CHUNKS);
            for (int i = 0; i < SOURCES; i++) {
                var id = UUID.randomUUID();
                var source = "doc" + i;
                job.setObject(1, id);
                job.setString(2, scope);
                job.setString(3, source);
                job.setString(4, source);
                job.executeUpdate();
                head.setString(1, scope);
                head.setString(2, source);
                head.setObject(3, id);
                head.executeUpdate();
                entry.setObject(1, id);
                for (int j = 0; j < CHUNKS; j++) {
                    String text = Integer.toString(10000000 + i * CHUNKS + j);
                    var chunk = new DocumentChunk(text, j, List.of(), text, text, text, List.of());
                    var buffer = ByteBuffer.allocate(256);
                    ScaleTest.vector(text, 64).forEach(buffer::putFloat);
                    entry.setInt(2, j);
                    entry.setString(3, json.writeValueAsString(chunk));
                    entry.setBytes(4, buffer.array());
                    entry.addBatch();
                }
                entry.executeBatch();
                if ((i + 1) % 100 == 0) c.commit();
            }
            TaskSnapshot.invalidate(c, scope);
            c.commit();
            System.out.printf("sources=%d chunks/source=%d%n", SOURCES, CHUNKS);
        }
    }

    @Test void originalSdk(@TempDir Path root) throws Exception {
        String url = Boolean.getBoolean("task.scale.file") ? "jdbc:h2:file:" + root.resolve("catalog")
                : "jdbc:h2:mem:" + UUID.randomUUID();
        var db = JdbcConnectionPool.create(url, "sa", "");
        try {
            JDocIndex.migrate(db);
            var config = new JDocIndex.Config("a", root, URI.create("http://localhost"), "random64",
                    JDocIndex.Options.defaults());
            var model = new EmbeddingModel("random64", 64, 64, inputs -> inputs.stream()
                    .map(s -> ScaleTest.vector(s.equals("dimension check") ? "0" : s, 64)).toList());
            try (var index = JDocIndex.openWithModel(config, db, model);
                 var fast = JDocIndex.openWithModel(config, db, model)) {
                index.createCollection("docs");
                long beforeLoad = System.nanoTime();
                load(db);
                long loaded = System.nanoTime();
                var path = root.resolve("ann");
                var live = LiveLuceneIndex.tasks(db, "a", "docs", path);
                live.refresh();
                System.out.printf("100000 load=%.2fs build=%.2fs%n", (loaded - beforeLoad) / 1e9,
                        (System.nanoTime() - loaded) / 1e9);
                try (var ann = live) {
                    assertEquals(100000, ann.indexedChunks());
                    fast.projection("docs", ann);
                    assertThrows(IllegalArgumentException.class, () -> fast.projection("other", ann));
                    var keys = index.jobKeys("docs");
                    var denied = keys.issue("a", "docs", new JdbcRagKeys.Policy(Set.of(JOB_QUERY), Map.of()),
                            Instant.now().plusSeconds(120));
                    try (var limited = index.authorized("docs", denied.token())) {
                        limited.projection("docs", ann);
                        assertTrue(limited.search("docs", "111", 10).isEmpty());
                        assertTrue(keys.revoke(denied.id()));
                        assertThrows(SecurityException.class, () -> limited.search("docs", "111", 10));
                    }
                    ScaleTest.prime(q -> index.search("docs", q, 10).size(), q -> fast.search("docs", q, 10).size());
                    var exact = new long[30];
                    var approx = new long[30];
                    int hits = 0;
                    for (int i = 0; i < exact.length; i++) {
                        String query = Integer.toString(20000000 + i);
                        long start = System.nanoTime();
                        var truth = index.search("docs", query, 10);
                        exact[i] = System.nanoTime() - start;
                        start = System.nanoTime();
                        var result = fast.search("docs", query, 10);
                        approx[i] = System.nanoTime() - start;
                        hits += result.stream().filter(truth::contains).count();
                    }
                    for (var times : List.of(exact, approx)) {
                        Arrays.sort(times);
                        System.out.printf("p50 %.2f p95 %.2f ms%n", times[14]/1e6, times[28]/1e6);
                    }
                    System.out.println("recall " + hits + "/300");
                    if (hits < 285) throw new AssertionError();
                    long started = System.nanoTime();
                    var latencies = new long[240];
                    try (var executor = java.util.concurrent.Executors.newFixedThreadPool(8)) {
                        var tasks = new ArrayList<java.util.concurrent.Future<?>>();
                        for (int i = 0; i < latencies.length; i++) {
                            int slot = i;
                            tasks.add(executor.submit(() -> {
                                long before = System.nanoTime();
                                var result = fast.search("docs", Integer.toString(20000000 + slot), 10);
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
                    int changes = Integer.getInteger("task.scale.changes", 0);
                    assertTrue(changes >= 0 && changes < SOURCES - 1);
                    if (changes > 0) {
                        long begin = System.nanoTime();
                        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                            for (int i = 1; i <= changes; i++) {
                                String key = "doc" + i;
                                String query = Integer.toString(10000000 + i * CHUNKS);
                                var read = workers.submit(() -> fast.search("docs", query, 10));
                                index.delete("docs", key, "remove-" + i);
                                assertEquals(10, read.get().size());
                                var after = fast.search("docs", query, 10);
                                assertEquals(10, after.size());
                                assertTrue(after.stream().noneMatch(hit -> hit.sourceKey().equals(key)));
                            }
                        }
                        ann.refresh();
                        System.out.printf("mixed deletes=%d searches=%d seconds=%.2f%n", changes, changes * 2,
                                (System.nanoTime() - begin) / 1e9);
                    }
                    index.delete("docs", "doc0", "remove");
                    var remaining = index.search("docs", "10000000", 10);
                    assertTrue(remaining.stream().noneMatch(hit -> hit.sourceKey().equals("doc0")));
                    var fresh = fast.search("docs", "10000000", 10);
                    assertEquals(10, fresh.size());
                    // A refresh can finish before the read. ANN and exact order need not coincide.
                    assertTrue(fresh.stream().filter(remaining::contains).count() >= 8);
                    assertTrue(fresh.stream().noneMatch(hit -> hit.sourceKey().equals("doc0")));
                    assertEquals(100000, ann.indexedChunks());
                }
            }
        } finally {
            db.dispose();
        }
    }
}
