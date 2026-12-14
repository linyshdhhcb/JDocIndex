package dev.docindex.app;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;
import java.util.Map;
import java.util.Set;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class JdbcJobsIT {
    @Test void sharedPayloadAcrossRevisions(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("delta"));
        JDocIndex.migrateJobs(db);
        var model = EmbeddingModel.characterNgrams(64);
        var jobs = JDocIndex.jobs(db, root, "tenant", "docs", JDocIndex.Options.defaults(), model);
        java.util.UUID previous = null;
        for (int revision = 1; revision <= 2; revision++) {
            var file = Files.writeString(root.resolve("input.md"), "# Stable\n" + "pressure ".repeat(420)
                    + "\n# Changed\nrevision " + revision);
            var id = jobs.submit("pump", "r" + revision, file);
            assertTrue(jobs.runNext());
            assertTrue(jobs.review(id, jobs.status(id).qualityHash(), "ops", true));
            if (revision == 2) {
                try (var c = db.getConnection(); var s = c.createStatement()) {
                    s.execute("ALTER TABLE jdi_job_v1 ADD CONSTRAINT fail_switch CHECK "
                            + "(generation <> 2 OR blocks_kept IS NULL)");
                    assertThrows(java.sql.SQLException.class, jobs::runNext);
                    assertEquals("FAILED", jobs.status(id).state());
                    assertEquals(previous, jobs.search("pressure", 1).getFirst().job());
                    s.execute("ALTER TABLE jdi_job_v1 DROP CONSTRAINT fail_switch");
                }
                assertTrue(jobs.retry(id));
            }
            assertTrue(jobs.runNext());
            assertEquals("PUBLISHED", jobs.status(id).state());
            assertEquals(id, jobs.search("pressure", 1).getFirst().job());
            previous = id;
        }
        try (var c = db.getConnection(); var s = c.createStatement(); var rows = s.executeQuery(
                "SELECT payload FROM jdi_entry_v1 GROUP BY payload HAVING COUNT(DISTINCT job_id)=2")) {
            assertTrue(rows.next());
            assertNotNull(rows.getString(1));
        }
        jobs.delete("pump", "delete");
        assertTrue(jobs.search("pressure", 3).isEmpty());
        try (var c = db.getConnection(); var s = c.createStatement(); var rows = s.executeQuery(
                "SELECT blocks_kept,blocks_added,blocks_removed FROM jdi_job_v1 ORDER BY generation")) {
            assertTrue(rows.next());
            int first = rows.getInt(2);
            assertTrue(rows.next());
            assertTrue(rows.getInt(1) > 0 && rows.getInt(2) > 0);
            assertEquals(first, rows.getInt(1) + rows.getInt(3));
            int second = rows.getInt(1) + rows.getInt(2);
            assertTrue(rows.next());
            assertEquals(second, rows.getInt(3));
        }
    }

    @Test void requestStripes(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("tasks").toAbsolutePath());
        JDocIndex.migrateJobs(db);
        var jobs = JDocIndex.jobs(db, root, "tenant", "docs", JDocIndex.Options.defaults(),
                EmbeddingModel.characterNgrams(128));
        var file = Files.writeString(root.resolve("a.txt"), "Pump");
        var id = jobs.submit("a", "init", file);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
             var c = db.getConnection()) {
            c.setAutoCommit(false);
            try (var lock = c.createStatement(); var rows = lock.executeQuery("SELECT * FROM jdi_profile_v1 FOR UPDATE")) {
                assertTrue(rows.next());
                var other = pool.submit(() -> jobs.submit("other", "parallel", file));
                assertNotEquals(id, other.get(5, java.util.concurrent.TimeUnit.SECONDS));
            } finally { c.rollback(); }
            var futures = new java.util.ArrayList<java.util.concurrent.Future<java.util.UUID>>();
            for (int i = 0; i < 12; i++) futures.add(pool.submit(() -> jobs.submit("a", "shared", file)));
            for (var future : futures) assertEquals(id, future.get());
            assertThrows(IllegalArgumentException.class, () -> jobs.submit("other", "shared", file));
        }
    }

    @Test void rollbackCleansOnlyRejectedSnapshot(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("tasks").toAbsolutePath());
        JDocIndex.migrateJobs(db);
        var jobs = JDocIndex.jobs(db, root, "tenant", "docs", JDocIndex.Options.defaults(),
                EmbeddingModel.characterNgrams(128));
        var file = Files.writeString(root.resolve("sample.txt"), "Pump");
        var accepted = jobs.submit("first", "one", file);
        try (var c = db.getConnection(); var stmt = c.createStatement()) {
            stmt.execute("ALTER TABLE jdi_job_v1 ADD CONSTRAINT fail_second CHECK (src <> 'second')");
        }
        assertThrows(java.sql.SQLException.class, () -> jobs.submit("second", "two", file));
        assertEquals(accepted, jobs.submit("first", "one", file));
        try (var files = Files.walk(root)) {
            assertEquals(1, files.filter(Files::isRegularFile)
                    .filter(path -> path.toString().contains("snapshots")).count());
        }
    }

    @Test void retryBudget(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("tasks").toAbsolutePath());
        JDocIndex.migrateJobs(db);
        var jobs = JDocIndex.jobs(db, root, "tenant", "docs", JDocIndex.Options.defaults(),
                EmbeddingModel.characterNgrams(128));
        var id = jobs.submit("manual", "first", Files.writeString(root.resolve("sample.txt"), "Pump"));
        try (var c = db.getConnection(); var stmt = c.prepareStatement("UPDATE jdi_job_v1 SET stage='FAILED' WHERE id=?")) {
            stmt.setObject(1, id);
            for (int i = 0; i < 4; i++) {
                assertEquals(1, stmt.executeUpdate());
                assertEquals(i < 3, jobs.retry(id));
            }
        }
    }

    @Test void reclaimExpiredWorkerAndFenceLateResult(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("tasks").toAbsolutePath());
        JDocIndex.migrateJobs(db);
        var model = EmbeddingModel.characterNgrams(128);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var paused = new EmbeddingModel(model.identity(), 128, 4, texts -> {
            entered.countDown();
            if (!release.await(30, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("timeout");
            return model.embed(texts);
        });
        var options = JDocIndex.Options.defaults();
        var first = JDocIndex.jobs(db, root, "tenant", "docs", options, paused);
        var second = JDocIndex.jobs(db, root, "tenant", "docs", options, model);
        var id = first.submit("manual", "first", Files.writeString(root.resolve("sample.txt"), "Pressure 1.5 bar"));
        assertTrue(first.runNext());
        assertTrue(first.review(id, first.status(id).qualityHash(), "operator", true));
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var late = pool.submit(first::runNext);
            try {
                assertTrue(entered.await(20, java.util.concurrent.TimeUnit.SECONDS));
                assertFalse(second.runNext());
                try (var c = db.getConnection(); var stmt = c.createStatement()) {
                    stmt.executeUpdate("UPDATE jdi_job_v1 SET lease_end=CURRENT_TIMESTAMP + INTERVAL '30' SECOND");
                    long deadline = System.nanoTime() + 10_000_000_000L;
                    while (true) {
                        try (var row = stmt.executeQuery("SELECT lease_end > CURRENT_TIMESTAMP + INTERVAL '4' MINUTE FROM jdi_job_v1")) {
                            if (row.next() && row.getBoolean(1)) break;
                        }
                        assertTrue(System.nanoTime() < deadline, "embedding lease was not renewed");
                        Thread.sleep(100);
                    }
                }
                try (var c = db.getConnection(); var s = c.prepareStatement(
                        "UPDATE jdi_job_v1 SET lease_end=CURRENT_TIMESTAMP - INTERVAL '1' MINUTE WHERE id=?")) {
                    s.setObject(1, id);
                    assertEquals(1, s.executeUpdate());
                }
                assertTrue(second.runNext());
            } finally { release.countDown(); }
            assertTrue(late.get());
        }
        assertEquals("PUBLISHED", second.status(id).state());
        assertEquals(1, second.search("pressure", 10).size());
        var isolated = JDocIndex.jobs(db, root, "another", "docs", options, model);
        assertThrows(java.util.NoSuchElementException.class, () -> isolated.status(id));
        assertFalse(isolated.cancel(id));
    }

    @Test void publishResumeAndFence(@TempDir Path root) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("tasks").toAbsolutePath());
        JDocIndex.migrateJobs(db);
        var base = EmbeddingModel.characterNgrams(128);
        var attempts = new AtomicInteger();
        var unreliable = new EmbeddingModel(base.identity(), 128, 1, texts -> {
            if (attempts.incrementAndGet() == 2) throw new IOException("inference failed");
            return base.embed(texts);
        });
        var options = JDocIndex.Options.defaults();
        var first = JDocIndex.jobs(db, root, "tenant", "manual", options, unreliable);
        var file = Files.writeString(root.resolve("doc.md"), "# Pressure\nPump pressure is 1.5 bar.\n\n" +
                "# Safety\nFollow instructions.\n\n" + "Documentation about equipment. ".repeat(640));
        JdbcRagKeys.install(db);
        var keys = new JdbcRagKeys(db, base);
        var issued = keys.issue("tenant", "manual", new JdbcRagKeys.Policy(Set.of(JOB_QUERY),
                Map.of("pump", Set.of(JOB_SEARCH, JOB_SUBMIT, JOB_STATUS, JOB_REVIEW))),
                java.time.Instant.now().plusSeconds(300));
        var client = first.authorized(issued.token());
        keys.configureQuota("tenant", "manual", 1, 0);
        try (var held = JdbcRagKeys.reserveHost(db, "tenant", "manual", 0, 0)) {
            assertNotNull(held);
            assertEquals("53000", assertThrows(java.sql.SQLException.class,
                    () -> client.submit("pump", "1", file)).getSQLState());
            assertEquals("53000", assertThrows(java.sql.SQLException.class,
                    () -> first.search("pump", 1)).getSQLState());
        }
        keys.configureQuota("tenant", "manual", 0, 0);
        assertThrows(SecurityException.class, () -> client.submit("other", "other", root.resolve("absent")));
        assertThrows(SecurityException.class, client::runNext);
        var id = client.submit("pump", "1", file);
        assertThrows(SecurityException.class, () -> client.cancel(id));
        assertThrows(SecurityException.class, () -> client.retry(id));
        assertThrows(SecurityException.class, () -> client.delete("pump", "remove"));
        assertEquals(id, first.submit("pump", "1", file));
        try (var files = Files.list(root.resolve("snapshots"))) { assertEquals(1, files.count()); }
        assertTrue(first.runNext());
        var status = first.status(id);
        assertEquals("REVIEW_REQUIRED", status.state());
        assertTrue(status.total() > 1);
        assertEquals(id, first.submit("pump", "same", file));
        assertThrows(IllegalArgumentException.class, () -> first.submit("different", "same", file));
        assertFalse(first.review(id, status.qualityHash(), "operator", false));
        assertFalse(first.review(id, status.qualityHash(), "operator", false, " "));
        assertFalse(first.review(id, "bad", "operator", true));
        assertTrue(client.review(id, status.qualityHash(), "operator", true));
        assertEquals(issued.id().toString(), client.status(id).reviewer());
        assertThrows(IOException.class, first::runNext);
        assertEquals(1, first.status(id).completed());
        var second = JDocIndex.jobs(db, root, "tenant", "manual", options, base);
        assertTrue(second.search("pump", 1).isEmpty());
        assertTrue(second.retry(id));
        assertTrue(second.runNext());
        assertEquals("PUBLISHED", second.status(id).state());
        assertEquals(id, second.search("pump", 1).getFirst().job());
        var reader = second.authorized(issued.token());
        assertEquals(id, reader.search("pump", 1).getFirst().job());
        var limited = keys.issue("tenant", "manual", new JdbcRagKeys.Policy(Set.of(JOB_QUERY), Map.of()),
                java.time.Instant.now().plusSeconds(300));
        assertTrue(second.authorized(limited.token()).search("pump", 1).isEmpty());
        assertTrue(keys.revoke(issued.id()));
        assertThrows(SecurityException.class, () -> client.status(id));
        assertThrows(SecurityException.class, () -> reader.search("pump", 1));
        var changed = Files.writeString(file, "Replacement");
        var replacement = second.submit("pump", "2", changed);
        assertTrue(second.runNext());
        var pending = second.status(replacement);
        assertTrue(second.review(replacement, pending.qualityHash(), "operator", true));
        Files.writeString(root.resolve("artifacts").resolve(pending.artifact()).resolve("document.md"), "modified");
        assertThrows(IOException.class, second::runNext);
        assertEquals(id, second.search("pump", 1).getFirst().job());
        var newer = second.submit("pump", "3", file);
        assertEquals("SUPERSEDED", second.status(replacement).state());
        assertTrue(second.cancel(newer));
        assertFalse(second.retry(newer));
        assertEquals(id, second.search("pump", 1).getFirst().job());
        assertFalse(second.runNext());
        var tombstone = second.delete("pump", "4");
        assertEquals(tombstone, second.delete("pump", "4"));
        assertTrue(second.search("pump", 1).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> second.submit("pump", "4", file));
    }
}
