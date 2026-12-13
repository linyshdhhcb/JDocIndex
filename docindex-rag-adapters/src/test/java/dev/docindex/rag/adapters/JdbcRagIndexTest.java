package dev.docindex.rag.adapters;

import dev.docindex.rag.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class JdbcRagIndexTest {
    private static final EmbeddingModel MODEL = EmbeddingModel.characterNgrams(64);
    private static final ChunkStrategy SPLIT = Splitters.recursive(32);
    private static final JdbcRagIndex.Access OWNER = (t, c, s, a) -> true;

    private JdbcDataSource database(Path dir) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + dir.resolve("catalog").toAbsolutePath() + ";LOCK_TIMEOUT=10000");
        JdbcRagIndex.install(db);
        return db;
    }

    @Test void diskPagingAndAccess(@TempDir Path dir) throws Exception {
        var db = database(dir);
        var writer = new JdbcRagIndex(db, "a", "manual", MODEL, OWNER);
        var other = new JdbcRagIndex(db, "b", "manual", MODEL, OWNER);
        assertTrue(writer.put("private", 1, "secret", SPLIT));
        assertTrue(writer.put("shared", 1, "abc".repeat(257), Splitters.recursive(3)));
        assertTrue(other.put("shared", 1, "secret", SPLIT));
        var offline = new EmbeddingModel(MODEL.identity(), MODEL.dimensions(), 1, _ -> fail("duplicate inference"));
        assertFalse(new JdbcRagIndex(db, "a", "manual", offline, OWNER).put("private", 1, "secret", SPLIT));
        assertEquals(258, writer.search("abc", 300).size());
        var enabled = new AtomicBoolean(true);
        var reader = new JdbcRagIndex(database(dir), "a", "manual", MODEL, (tenant, collection, source, action) ->
                enabled.get() && tenant.equals("a") && collection.equals("manual") &&
                        (action == JdbcRagIndex.Action.QUERY ||
                                action == JdbcRagIndex.Action.SEARCH && source.equals("shared")));
        assertEquals("abc", reader.search("secret", 1).getFirst().passage().text());
        assertThrows(SecurityException.class, () -> reader.delete("shared", 2));
        assertThrows(SecurityException.class, () -> reader.put("shared", 2, "tamper", SPLIT));
        enabled.set(false);
        assertThrows(SecurityException.class, () -> reader.search("abc", 1));
        assertTrue(writer.delete("shared", 2));
        assertFalse(writer.delete("shared", 2));
        assertThrows(IllegalArgumentException.class, () -> writer.put("shared", 1, "abc", SPLIT));
        assertEquals(1, writer.search("abc", 300).size());
        assertEquals("secret", other.search("abc", 1).getFirst().passage().text());
    }

    @Test void concurrentPublication(@TempDir Path dir) throws Exception {
        var db = database(dir);
        try (var anchor = db.getConnection(); var pool = Executors.newFixedThreadPool(16)) {
            var ready = new CountDownLatch(1);
            var jobs = new ArrayList<Future<?>>();
            var inserted = new AtomicInteger();
            for (int n = 0; n < 64; n++) {
                int i = n;
                jobs.add(pool.submit(() -> {
                    var index = new JdbcRagIndex(db, "a", "docs", MODEL, OWNER);
                    ready.await();
                    if (index.put("same", 1, "shared", SPLIT)) inserted.incrementAndGet();
                    assertTrue(index.put("source" + i, 1, "article " + i, SPLIT));
                    assertFalse(index.search("article", 5).isEmpty());
                    return null;
                }));
            }
            ready.countDown();
            for (var job : jobs) job.get(60, TimeUnit.SECONDS);
            assertEquals(1, inserted.get());
            var index = new JdbcRagIndex(db, "a", "docs", MODEL, OWNER);
            assertEquals(65, index.search("article", 100).size());
            assertThrows(IllegalArgumentException.class, () -> index.put("same", 1, "conflict", SPLIT));
            try (var s = anchor.createStatement()) {
                s.execute("ALTER TABLE jdi_chunk_v1 ADD CONSTRAINT reject_second CHECK(ordinal_no < 1)");
            }
            assertThrows(java.io.IOException.class, () -> index.put("same", 2, "xyz".repeat(30), SPLIT));
            assertEquals("shared", index.search("shared", 1).getFirst().passage().text());
        }
    }
}
