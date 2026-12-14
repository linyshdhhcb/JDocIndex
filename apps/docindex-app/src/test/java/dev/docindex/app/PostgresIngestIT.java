package dev.docindex.app;

import dev.docindex.app.pg.*;


import dev.docindex.api.InputSnapshot;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresIngestRequests;
import dev.docindex.store.postgres.PostgresOutbox;
import dev.docindex.store.postgres.PostgresOutbox.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_JDBC_URL", matches = ".+")
@org.junit.jupiter.api.extension.ExtendWith(IsolatedIndexDatabase.class)
final class PostgresIngestIT {
    @TempDir
    Path snapshots;

    @Test
    void savesOutboxWithRequestAndReusesOnlyTheMatchingIntent() throws Exception {
        var db = testDatabase();
        IndexDatabase.migrate(db);
        String namespace = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var collection = collections.create(namespace, "docs", "test-model", "a".repeat(64), 3);
        assertThrows(IllegalArgumentException.class,
                () -> collections.create(namespace, "docs", "test-model", "b".repeat(64), 3));
        var requests = new PostgresIngestRequests(db);
        var store = new LocalInputSnapshotStore(snapshots, 1024);
        var first = store.capture(bytes("first revision"), "source.pdf");
        var second = store.capture(bytes("second revision"), "source.pdf");

        var accepted = requests.accept(collection, "manual", "key-one", snapshots, first, "test-pipeline");
        assertTrue(accepted.retainedInputSnapshot());
        assertEquals(1, accepted.result().generation());
        var replay = requests.accept(collection, "manual", "key-one", snapshots, first, "test-pipeline");
        assertEquals(accepted.result(), replay.result());
        assertFalse(replay.retainedInputSnapshot());
        var sameIntent = requests.accept(collection, "manual", "same-content", snapshots, first, "test-pipeline");
        assertEquals(accepted.result(), sameIntent.result());
        assertThrows(IllegalArgumentException.class,
                () -> requests.accept(collection, "manual", "key-one", snapshots, second, "test-pipeline"));
        seedActiveGeneration(db, accepted.result().sourceId(), accepted.result().jobId());
        var unchanged = requests.accept(collection, "manual", "identical-active", snapshots, first, "test-pipeline");
        assertEquals("UNCHANGED", unchanged.result().status());

        var replacement = requests.accept(collection, "manual", "key-two", snapshots, second, "test-pipeline");
        assertEquals(2, replacement.result().generation());
        assertNotEquals(accepted.result().jobId(), replacement.result().jobId());
        var state = requests.requireJob(namespace, replacement.result().jobId());
        assertEquals("ACCEPTED", state.status());
        assertEquals("PENDING", state.deliveryStatus());
        assertFalse(state.active());
        assertThrows(IllegalArgumentException.class, () -> requests.requireJob("outside", state.id()));

        var invalid = new InputSnapshot(first.path(), "invalid\0name.pdf", first.sizeBytes(), first.sha256());
        assertThrows(SQLException.class,
                () -> requests.accept(collection, "manual", "rollback", snapshots, invalid, "test-pipeline"));
        var afterRollback = requests.accept(collection, "manual", "rollback", snapshots, first, "test-pipeline");
        assertEquals(3, afterRollback.result().generation());
        assertEquals("PENDING", requests.requireJob(namespace, afterRollback.result().jobId()).deliveryStatus());
        var visible = collections.search(collection, List.of(1f, 0f, 0f), 5);
        assertEquals(1, visible.size());
        assertEquals(1, visible.getFirst().generation());
        assertEquals("published paragraph", visible.getFirst().content());
    }

    @Test
    void redeliversAfterAckLossWithTheSameTaskInstance() throws Exception {
        var db = testDatabase();
        IndexDatabase.migrate(db);
        String namespace = "test-" + UUID.randomUUID();
        var collection = new PostgresCollections(db).create(namespace, "docs", "test-model", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var snapshot = new LocalInputSnapshotStore(snapshots, 1024).capture(bytes("manual"), "manual.pdf");
        var job = requests.accept(collection, "manual", "key", snapshots, snapshot, "test-pipeline").result().jobId();
        var outbox = new PostgresOutbox(db);
        var scheduled = new ArrayList<String>();

        assertThrows(SimulatedStop.class, () -> outbox.dispatchNext(namespace, id -> {
            scheduled.add(id);
            throw new SimulatedStop();
        }));
        assertEquals(Outcome.IDLE, outbox.dispatchNext(namespace, scheduled::add));
        try (var dbConnection = db.getConnection(); var expire = dbConnection.prepareStatement("""
                UPDATE docindex.di_outbox SET claim_until = now() - interval '1 second' WHERE job_id = ?
                """)) {
            expire.setObject(1, job);
            assertEquals(1, expire.executeUpdate());
        }

        assertEquals(Outcome.DELIVERED, outbox.dispatchNext(namespace, scheduled::add));
        assertEquals(List.of(job + ":1", job + ":1"), scheduled);
        assertEquals(Outcome.IDLE, outbox.dispatchNext(namespace, scheduled::add));
        var state = requests.requireJob(namespace, job);
        assertEquals("ACCEPTED", state.status());
        assertEquals("DELIVERED", state.deliveryStatus());
        assertEquals(2, state.deliveryAttempts());
    }

    @Test
    void replaysDeletesAndUnchangedAfterRestoreAndFencesOldCancels() throws Exception {
        var db = testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var profile = collections.create(ns, "docs", "test-model", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var work = new dev.docindex.store.postgres.PostgresIndexWork(db);
        var store = new LocalInputSnapshotStore(snapshots, 1024);
        var a = store.capture(bytes("a"), "file.txt");
        var b = store.capture(bytes("b"), "file.txt");
        var first = requests.accept(profile, "s", "same", snapshots, a, "v").result();
        seedActiveGeneration(db, first.sourceId(), first.jobId());
        var unchanged = requests.accept(profile, "s", "u", snapshots, a, "v").result();
        var second = requests.accept(profile, "s", "b", snapshots, b, "v").result();
        var third = requests.accept(profile, "s", "a", snapshots, a, "v").result();
        assertEquals(3, third.generation());
        assertEquals("SUPERSEDED", work.cancel(ns, second.jobId()));
        assertEquals("CLOSED", requests.requireJob(ns, second.jobId()).deliveryStatus());
        assertThrows(IllegalArgumentException.class, () -> work.cancel("alien", third.jobId()));
        assertEquals("CANCELLED", work.cancel(ns, third.jobId()));
        assertEquals("CANCELLED", work.cancel(ns, third.jobId()));
        assertTrue(requests.requireJob(ns, first.jobId()).active());
        var pending = requests.accept(profile, "s", "pending", snapshots, b, "v").result();
        assertEquals(5, pending.generation());
        var deletion = requests.delete(profile, "s", "same");
        assertEquals(6, deletion.revision());
        assertEquals("CANCELLED", requests.requireJob(ns, pending.jobId()).status());
        assertTrue(collections.search(profile, List.of(1f, 0f, 0f), 3).isEmpty());
        var restored = requests.accept(profile, "s", "restore", snapshots, a, "v").result();
        assertEquals(7, restored.generation());
        assertEquals(deletion, requests.delete(profile, "s", "same"));
        assertEquals(unchanged, requests.accept(profile, "s", "u", snapshots, a, "v").result());
        assertEquals("ACCEPTED", requests.requireJob(ns, restored.jobId()).status());
        assertThrows(IllegalArgumentException.class, () -> requests.delete(profile, "another", "same"));
    }

    @Test
    void boundsDeliveryFailuresAndRecoversMissingDispatchOnlyOnRequest() throws Exception {
        var db = testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var profile = new PostgresCollections(db).create(ns, "docs", "test-model", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var work = new dev.docindex.store.postgres.PostgresIndexWork(db);
        var snapshot = new LocalInputSnapshotStore(snapshots, 1024).capture(bytes("content"), "file.txt");
        UUID job = requests.accept(profile, "s", "k", snapshots, snapshot, "v").result().jobId();
        var outbox = new PostgresOutbox(db);
        for (int i = 1; i <= 5; i++) {
            assertEquals(i < 5 ? Outcome.RETRY_PENDING : Outcome.EXHAUSTED,
                    outbox.dispatchNext(ns, ignored -> { throw new IllegalStateException(); }));
            assertEquals(Outcome.IDLE, outbox.dispatchNext(ns, ignored -> {}));
            if (i < 5) {
                try (var conn = db.getConnection(); var ready = conn.prepareStatement("""
                        UPDATE docindex.di_outbox SET next_attempt_at=now() WHERE job_id=? AND next_attempt_at > now()
                        """)) {
                    ready.setObject(1, job);
                    assertEquals(1, ready.executeUpdate());
                }
            }
        }
        var failed = requests.requireJob(ns, job);
        assertEquals("FAILED", failed.status());
        assertEquals("DELIVERY_EXHAUSTED", failed.errorCode());
        assertEquals("ABSENT", failed.queueSnapshot());
        for (int i = 1; i <= 3; i++) {
            var recovery = work.retry(ns, job, "key-" + i, "operator");
            assertEquals(i + 1, recovery.dispatchSeq());
            assertEquals(3 - i, recovery.remaining());
            assertEquals(recovery, work.retry(ns, job, "key-" + i, "operator"));
            assertThrows(IllegalArgumentException.class, () -> work.retry(ns, job, "pending", "operator"));
            assertEquals(Outcome.DELIVERED, outbox.dispatchNext(ns, ignored -> {}));
        }
        assertThrows(IllegalArgumentException.class, () -> work.retry(ns, job, "four", "operator"));
        assertEquals(3, requests.requireJob(ns, job).recoveries());
        work.cancel(ns, job);
    }

    @Test
    void prunesOnlyAfterCompleteStableScansAndOnlyInTheScannedRoot() throws Exception {
        var db = testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var profile = new PostgresCollections(db).create(ns, "docs", "test", "a".repeat(64), 3);
        Path root = java.nio.file.Files.createDirectory(snapshots.resolve("source"));
        Path other = java.nio.file.Files.createDirectory(snapshots.resolve("other"));
        Path store = snapshots.resolve("data/snapshots");
        var file = java.nio.file.Files.writeString(root.resolve("gone.txt"), "first");
        java.nio.file.Files.writeString(other.resolve("gone.txt"), "other");
        var initial = DirectoryScan.run(db, profile, root, store, 16, "v", true);
        DirectoryScan.run(db, profile, other, store, 16, "v", true);
        var requests = new PostgresIngestRequests(db);
        UUID original;
        try (var conn = db.getConnection(); var query = conn.prepareStatement(
                "SELECT job_id FROM docindex.di_scan_file WHERE scan_id=?")) {
            query.setObject(1, initial.scanId());
            try (var row = query.executeQuery()) {
                assertTrue(row.next());
                original = row.getObject(1, UUID.class);
            }
        }
        java.nio.file.Files.delete(file);
        java.nio.file.Files.writeString(root.resolve("a.txt"), "normal");
        var bad = java.nio.file.Files.writeString(root.resolve("z.txt"), "x".repeat(40));
        assertThrows(java.io.IOException.class, () -> DirectoryScan.run(db, profile, root, store, 16, "v", true));
        assertEquals("ACCEPTED", requests.requireJob(ns, original).status());
        java.nio.file.Files.delete(bad);
        assertEquals(0, DirectoryScan.run(db, profile, root, store, 16, "v", false).pruned());
        assertEquals("ACCEPTED", requests.requireJob(ns, original).status());
        assertEquals(1, DirectoryScan.run(db, profile, root, store, 16, "v", true).pruned());
        assertEquals("CANCELLED", requests.requireJob(ns, original).status());
        assertEquals(0, DirectoryScan.run(db, profile, root, store, 16, "v", true).pruned());
        try (var conn = db.getConnection(); var query = conn.prepareStatement("""
                SELECT (SELECT count(*) FROM docindex.di_source WHERE collection_id=? AND deleted_at IS NULL),
                       (SELECT count(*) FROM docindex.di_scan WHERE collection_id=? AND status='INCOMPLETE')
                """)) {
            query.setObject(1, profile.id());
            query.setObject(2, profile.id());
            try (var row = query.executeQuery()) {
                assertTrue(row.next());
                assertEquals(2, row.getInt(1));
                assertEquals(1, row.getInt(2));
            }
        }
    }

    @Test
    void gcRespectsReadersSharedSnapshotsAndBuildingVersionsAndResumes() throws Exception {
        var db = testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var profile = new PostgresCollections(db).create(ns, "docs", "test", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var work = new dev.docindex.store.postgres.PostgresIndexWork(db);
        var maintenance = new dev.docindex.store.postgres.PostgresMaintenance(db);
        Path root = snapshots.resolve("snapshots");
        var store = new LocalInputSnapshotStore(root, 1024);
        var a = store.capture(bytes("active"), "a.txt");
        var b = store.capture(bytes("pending"), "b.txt");
        var current = requests.accept(profile, "s", "a", root, a, "v").result();
        seedActiveGeneration(db, current.sourceId(), current.jobId());
        var pending = requests.accept(profile, "s", "b", root, b, "v").result();
        var shared = requests.accept(profile, "other", "other", root, b, "v").result();
        assertEquals(0, GenerationGc.run(db, snapshots, profile.id(), 0, true).candidates());
        assertTrue(java.nio.file.Files.exists(a.path()));
        work.cancel(ns, pending.jobId());
        assertEquals(1, GenerationGc.run(db, snapshots, profile.id(), 0, false).candidates());
        try (var guard = work.protect(pending.jobId())) {
            assertEquals(0, GenerationGc.run(db, snapshots, profile.id(), 0, true).purged());
        }
        assertEquals(1, GenerationGc.run(db, snapshots, profile.id(), 0, true).purged());
        assertTrue(java.nio.file.Files.exists(b.path()));
        assertTrue(requests.requireJob(ns, current.jobId()).active());
        requests.delete(profile, "s", "del");
        assertEquals(0, GenerationGc.run(db, snapshots, profile.id(), 7, false).candidates());
        assertEquals(a.path().getParent().getFileName() + "/document.txt",
                maintenance.mark(profile.id(), current.jobId(), 0).snapshot());
        java.nio.file.Files.delete(a.path());
        assertEquals(1, GenerationGc.run(db, snapshots, profile.id(), 7, true).purged());
        try (var connection = db.getConnection(); var query = connection.prepareStatement(
                "SELECT count(*) FROM docindex.di_chunk_payload WHERE source_id=?")) {
            query.setObject(1, current.sourceId());
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
        }
        assertFalse(java.nio.file.Files.exists(a.path().getParent()));
        assertEquals("PUBLISHED", requests.requireJob(ns, current.jobId()).status());
        assertEquals(current, requests.accept(profile, "s", "a", root, a, "v").result());
        work.cancel(ns, shared.jobId());
        assertEquals(1, GenerationGc.run(db, snapshots, profile.id(), 0, true).purged());
        assertFalse(java.nio.file.Files.exists(b.path()));
        assertEquals(0, GenerationGc.run(db, snapshots, profile.id(), 0, true).purged());
    }

    private static void seedActiveGeneration(PGSimpleDataSource db, UUID sourceId, UUID jobId) throws SQLException {
        try (var connection = db.getConnection()) {
            connection.setAutoCommit(false);
            try (var generation = connection.prepareStatement("""
                    UPDATE docindex.di_generation SET state = 'PUBLISHED', manifest_hash = repeat('a', 64),
                        published_at = now() WHERE source_id = ? AND generation = 1
                    """); var job = connection.prepareStatement("""
                    UPDATE docindex.di_job SET business_status = 'PUBLISHED' WHERE id = ?
                    """); var source = connection.prepareStatement("""
                    UPDATE docindex.di_source SET active_generation = 1 WHERE id = ?
                    """); var chunk = connection.prepareStatement("""
                    INSERT INTO docindex.di_chunk (collection_id, source_id, generation, ordinal, id, content,
                        provenance, embedding, dimensions, profile_hash)
                    SELECT c.id, s.id, 1, 0, 'first', 'published paragraph', '{}', '[1,0,0]',
                        c.dimensions, c.profile_hash
                    FROM docindex.di_source s JOIN docindex.di_collection c ON c.id = s.collection_id WHERE s.id = ?
                    """)) {
                generation.setObject(1, sourceId);
                generation.executeUpdate();
                job.setObject(1, jobId);
                job.executeUpdate();
                source.setObject(1, sourceId);
                source.executeUpdate();
                chunk.setObject(1, sourceId);
                chunk.executeUpdate();
                connection.commit();
            }
        }
    }

    static PGSimpleDataSource testDatabase() {
        return IsolatedIndexDatabase.dataSource();
    }

    static PGSimpleDataSource adminDatabase() {
        var db = new PGSimpleDataSource();
        db.setUrl(System.getenv("DOCINDEX_TEST_JDBC_URL"));
        db.setUser(System.getenv().getOrDefault("DOCINDEX_TEST_JDBC_USER", "docindex"));
        db.setPassword(System.getenv("DOCINDEX_TEST_JDBC_PASSWORD"));
        db.setConnectTimeout(5);
        return db;
    }

    private static ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static final class SimulatedStop extends Error {
    }
}
