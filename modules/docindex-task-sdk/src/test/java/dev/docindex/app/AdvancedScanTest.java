package dev.docindex.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.app.jdbc.TaskSearch;
import dev.docindex.app.jdbc.TaskSnapshot;
import dev.docindex.rag.*;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class AdvancedScanTest {
    private static final int DIMS = 4096;
    private static final String COLLECTION = "docs";
    private static final String SCOPE = TaskSnapshot.scope("fixture", COLLECTION);
    private static final String QUERY = "育苗";
    private final AtomicInteger calls = new AtomicInteger();
    private Runnable onQuery = () -> {};
    private final EmbeddingModel model = new EmbeddingModel("dimension-test", DIMS, 8, texts -> {
        calls.incrementAndGet();
        onQuery.run();
        return texts.stream().map(q -> vector(q.contains("巡查") ? 3 : 1)).toList();
    });

    private static List<Float> vector(int index) {
        var values = new ArrayList<>(Collections.nCopies(DIMS, 0f));
        values.set(index % 11, 1f);
        values.set(DIMS - 1, .5f);
        return values;
    }

    private JDocIndex.DocumentIndexer open(JdbcConnectionPool db, Path root) throws Exception {
        JDocIndex.migrate(db);
        var config = new JDocIndex.Config("fixture", root, URI.create("http://localhost"),
                "dimension-test", JDocIndex.Options.defaults());
        var sdk = JDocIndex.openWithModel(config, db, model);
        sdk.createCollection(COLLECTION);
        calls.set(0);
        return sdk;
    }

    // Use the same published task rows as a worker, with deterministic inline vectors and ties.
    private static void load(JdbcConnectionPool db, String source, int count, TaskSearch.Snapshot reference)
            throws Exception {
        var json = new ObjectMapper();
        var id = UUID.randomUUID();
        try (var c = db.getConnection();
             var job = c.prepareStatement("""
                     INSERT INTO jdi_job_v1(id,scope_id,src,generation,request_id,stage,completed,total)
                     VALUES(?,?,?,1,?,'PUBLISHED',?,?)
                     """);
             var head = c.prepareStatement("INSERT INTO jdi_head_v1 VALUES(?,?,2,?)");
             var entry = c.prepareStatement("""
                     INSERT INTO jdi_entry_v1(job_id,seq,chunk_json,embedding,provenance) VALUES(?,?,?,?,'{}')
                     """)) {
            c.setAutoCommit(false);
            job.setObject(1, id);
            job.setString(2, SCOPE);
            job.setString(3, source);
            job.setString(4, source);
            job.setInt(5, count);
            job.setInt(6, count);
            job.executeUpdate();
            head.setString(1, SCOPE);
            head.setString(2, source);
            head.setObject(3, id);
            head.executeUpdate();
            entry.setObject(1, id);
            for (int i = 0; i < count; i++) {
                var text = source + " " + i + (i % 2 == 0 ? " 育苗" : " 巡查");
                var chunk = new DocumentChunk(source + "-" + i, i, List.of(), text, text, text, List.of());
                var buffer = ByteBuffer.allocate(DIMS * 4);
                var values = vector(i);
                values.forEach(buffer::putFloat);
                entry.setInt(2, i);
                entry.setString(3, json.writeValueAsString(chunk));
                entry.setBytes(4, buffer.array());
                entry.executeUpdate();
                if (reference != null) reference.add(new TaskSearch.Chunk(chunk.id(), source, 1, i, text, "{}"), values);
                if ((i+1) % 128 == 0) c.commit();
            }
            try (var payload = c.prepareStatement("""
                    INSERT INTO jdi_payload_v1(hash,data) SELECT ?,embedding FROM jdi_entry_v1
                    WHERE job_id=? AND seq=1
                    """);
                 var link = c.prepareStatement("UPDATE jdi_entry_v1 SET payload=?,embedding=X'' WHERE job_id=? AND seq=1")) {
                String key = UUID.randomUUID().toString().replace("-", "").repeat(2);
                for (var statement : List.of(payload, link)) {
                    statement.setString(1, key);
                    statement.setObject(2, id);
                    assertEquals(1, statement.executeUpdate());
                }
            }
            TaskSnapshot.invalidate(c, SCOPE);
            c.commit();
        }
    }

    @Test void wideVectorsCanBeReadWithoutAFullSnapshot(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:file:" + root.resolve("tasks") + ";CACHE_SIZE=4096", "sa", "");
        try (var sdk = open(db, root)) {
            int previous = 0;
            for (int rows : new int[]{100, 1000, 5000}) {
                load(db, "s" + rows, rows - previous, null);
                previous = rows;
                measure(sdk, rows);
            }
        } finally {
            db.dispose();
        }
    }

    private void measure(JDocIndex.DocumentIndexer sdk, int rows) throws Exception {
        int runs = Integer.getInteger("advanced.runs", 1);
        var warm = new long[runs];
        var runtime = Runtime.getRuntime();
        var peak = new java.util.concurrent.atomic.AtomicLong();
        var sampler = Thread.startVirtualThread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                peak.accumulateAndGet(runtime.totalMemory() - runtime.freeMemory(), Math::max);
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            }
        });
        calls.set(0);
        long first = 0;
        try {
            for (int i = -1; i < runs; i++) {
                var start = System.nanoTime();
                var result = sdk.advanced(COLLECTION, QUERY, TaskSearch.Options.hybrid(12), null);
                long elapsed = System.nanoTime() - start;
                assertEquals(12, result.size());
                if (i == -1) first = elapsed;
                else warm[i] = elapsed;
            }
        } finally {
            sampler.interrupt();
            sampler.join();
        }
        assertEquals(1 + runs, calls.get());
        Arrays.sort(warm);
        System.out.printf(Locale.ROOT, "H2 rows=%d dims=%d calls=%d first=%.1fms warmP50=%.1fms warmP95=%.1fms heapSample=%.1fMiB%n",
                rows, DIMS, calls.get(), first / 1e6, warm[(runs - 1) / 2] / 1e6,
                warm[(int) Math.ceil(runs * .95) - 1] / 1e6, peak.get() / 1048576d);
    }

    @Test void retainsExactRankingTraceAndNeighborsAcrossPages(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        try (var sdk = open(db, root)) {
            var reference = new TaskSearch.Snapshot(null);
            load(db, "a", 67, reference);
            load(db, "b", 33, reference);
            for (var weights : List.of(List.of(1d, 0d), List.of(0d, 1d), List.of(.7, .3))) {
                var settings = new TaskSearch.Options(new SearchPlan(12, 22, .6, false, .95, 2),
                        weights.get(0), weights.get(1), List.of("巡查", QUERY));
                var boost = Retrieval.phraseBoost(.1);
                var expected = reference.rank(QUERY, settings, model, boost);
                calls.set(0);
                assertEquals(expected, sdk.advanced(COLLECTION, QUERY, settings, boost));
                assertEquals(settings.vector() == 0 ? 0 : 1, calls.get());
            }
        } finally {
            db.dispose();
        }
    }

    @Test void concurrentPrincipalsNeverScanDeniedOrNewerHeads(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:file:" + root.resolve("tasks") + ";CACHE_SIZE=4096", "sa", "");
        try (var sdk = open(db, root); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var keys = sdk.jobKeys(COLLECTION);
            var futures = new ArrayList<java.util.concurrent.Future<List<TaskSearch.Result>>>();
            var sources = List.of("a", "b");
            for (var source : sources) load(db, source, 2500, null);
            for (var source : sources) {
                var policy = new JdbcRagKeys.Policy(Set.of(JOB_QUERY), Map.of(source, Set.of(JOB_SEARCH)));
                var grant = keys.issue("fixture", COLLECTION, policy, Instant.now().plusSeconds(60));
                futures.add(pool.submit(() -> {
                    try (var account = sdk.authorized(COLLECTION, grant.token())) {
                        var options = new TaskSearch.Options(new SearchPlan(10, 25, 1, false, 1, 1),
                                1, 1, List.of(), new TaskSearch.Filter(sources, 1, 1));
                        return account.advanced(COLLECTION, QUERY, options, null);
                    }
                }));
            }
            for (int i = 0; i < futures.size(); i++) {
                var rows = futures.get(i).get();
                assertEquals(10, rows.size());
                for (var row : rows) {
                    assertEquals(sources.get(i), row.hit().sourceKey());
                    assertEquals(1, row.hit().generation());
                    for (var neighbor : row.context()) assertEquals(sources.get(i), neighbor.sourceKey());
                }
            }
            assertEquals(2, calls.get());
            var empty = new TaskSearch.Options(new SearchPlan(1, 1, 1, false, 1, 0),
                    1, 1, List.of(), new TaskSearch.Filter(sources, 2, 2));
            assertTrue(sdk.advanced(COLLECTION, QUERY, empty, null).isEmpty());
            assertEquals(2, calls.get());
        } finally {
            db.dispose();
        }
    }

    @Test void missingChunksAndInvalidVectorsFailInsteadOfPartialRanking(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        try (var sdk = open(db, root)) {
            load(db, "a", 66, null);
            try (var c = db.getConnection(); var s = c.createStatement()) {
                var hybrid = TaskSearch.Options.hybrid(5);
                s.executeUpdate("UPDATE jdi_entry_v1 SET embedding=X'00000000' WHERE seq=65");
                assertThrows(IOException.class, () -> sdk.advanced(COLLECTION, QUERY, hybrid, null));
                var lexical = new TaskSearch.Options(hybrid.plan(), 1, 0, List.of());
                calls.set(0);
                assertEquals(5, sdk.advanced(COLLECTION, QUERY, lexical, null).size());
                assertEquals(0, calls.get());
                s.executeUpdate("DELETE FROM jdi_entry_v1 WHERE seq=63");
                assertThrows(IOException.class, () -> sdk.advanced(COLLECTION, QUERY, lexical, null));
            }
        } finally {
            db.dispose();
        }
    }

    @Test void externalCallsHoldNoConnectionAndCannotOutliveAuthorization(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        try (var sdk = open(db, root)) {
            load(db, "a", 10, null);
            var keys = sdk.jobKeys(COLLECTION);
            var policy = new JdbcRagKeys.Policy(Set.of(JOB_QUERY, JOB_SEARCH), Map.of());
            var grant = keys.issue("fixture", COLLECTION, policy, Instant.now().plusSeconds(60));
            var hybrid = TaskSearch.Options.hybrid(5);
            try (var reader = sdk.authorized(COLLECTION, grant.token())) {
                onQuery = () -> assertEquals(0, db.getActiveConnections());
                assertThrows(SecurityException.class, () -> reader.advanced(COLLECTION, QUERY, hybrid, (q, hits) -> {
                    assertEquals(0, db.getActiveConnections());
                    assertTrue(assertDoesNotThrow(() -> keys.revoke(grant.id())));
                    return Collections.nCopies(hits.size(), .5);
                }));
            }
            onQuery = () -> assertDoesNotThrow(() -> {
                try (var c = db.getConnection(); var s = c.createStatement()) {
                    assertEquals(1, s.executeUpdate("UPDATE jdi_job_v1 SET generation=2"));
                }
            });
            assertThrows(IOException.class, () -> sdk.advanced(COLLECTION, QUERY, hybrid, null));
        } finally {
            db.dispose();
        }
    }

    @Test void excessWorkAndOversizedRowsFailClosed(@TempDir Path root) throws Exception {
        var db = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        try (var sdk = open(db, root)) {
            load(db, "a", 4, null);
            try (var c = db.getConnection(); var s = c.createStatement()) {
                var hybrid = TaskSearch.Options.hybrid(5);
                s.executeUpdate("UPDATE jdi_job_v1 SET completed=100001,total=100001");
                assertThrows(IOException.class, () -> sdk.advanced(COLLECTION, QUERY, hybrid, null));
                assertEquals(0, calls.get());
                s.executeUpdate("UPDATE jdi_job_v1 SET completed=4,total=4");
                s.executeUpdate("UPDATE jdi_entry_v1 SET chunk_json=REPEAT('x',262145) WHERE seq=0");
                assertThrows(IOException.class, () -> sdk.advanced(COLLECTION, QUERY, hybrid, null));
            }
        } finally {
            db.dispose();
        }
        var terms = new Bm25.QueryIndex(List.of(QUERY), 1);
        assertThrows(IOException.class, () -> terms.add(UUID.randomUUID(), QUERY));
    }
}
