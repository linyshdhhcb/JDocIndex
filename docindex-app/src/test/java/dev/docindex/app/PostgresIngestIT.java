package dev.docindex.app;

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

    private static PGSimpleDataSource testDatabase() {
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
