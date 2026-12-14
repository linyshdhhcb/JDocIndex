package dev.docindex.app;

import dev.docindex.cli.DocIndexMain;

import dev.docindex.app.jdbc.*;
import dev.docindex.app.pg.*;


import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.job.dbscheduler.DbSchedulerWorker;
import dev.docindex.store.postgres.PostgresCollections;
import dev.docindex.store.postgres.PostgresCollections.CollectionProfile;
import dev.docindex.store.postgres.PostgresIndexWork;
import dev.docindex.store.postgres.PostgresIndexWork.Attempt;
import dev.docindex.store.postgres.PostgresIndexWork.Claim;
import dev.docindex.store.postgres.PostgresIndexWork.Decision;
import dev.docindex.store.postgres.PostgresIndexWork.ClaimLost;
import dev.docindex.store.postgres.PostgresIndexWork.IndexedChunk;
import dev.docindex.store.postgres.PostgresIngestRequests;
import dev.docindex.store.postgres.PostgresIngestRequests.JobInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_JDBC_URL", matches = ".+")
@org.junit.jupiter.api.extension.ExtendWith(IsolatedIndexDatabase.class)
class PostgresWorkerIT {
    @TempDir Path data;

    @Test
    void recordsImmutableRejectionsWithoutDispatchOrEmbeddingAndRejectsStaleReviews() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var requests = new PostgresIngestRequests(db);
        var collection = new PostgresCollections(db).create(ns, "docs", "test-model", "d".repeat(64), 3);
        var work = new PostgresIndexWork(db);
        var input = Files.writeString(data.resolve("manual.md"), "edition one");
        String hash = "a".repeat(64);
        var resumed = new AtomicInteger();
        try (var scheduler = DbSchedulerWorker.start(db, claim -> {
            var attempt = work.begin(claim);
            if (attempt == null) {
                return;
            }
            if (attempt.checkpoint() == null) {
                work.prepare(attempt, "fixture", "c".repeat(64), hash, 1, true);
                return;
            }
            resumed.incrementAndGet();
            work.append(attempt, 0, List.of(new IndexedChunk("first", "edition one", "{}", List.of(1f, 0f, 0f))));
            work.publish(attempt);
        })) {
            var first = accept(requests, collection, input, "manual");
            await(scheduler, requests, ns, first, "REVIEW_REQUIRED");
            awaitQueueRemoval(db, first + ":1");
            assertEquals(0, resumed.get());
            var approved = work.decide(ns, first, hash, "alice", "ok", Decision.APPROVE, null);
            assertEquals(approved, work.decide(ns, first, hash, "alice", "ok", Decision.APPROVE, null));
            assertTrue(await(scheduler, requests, ns, first, "PUBLISHED").active());

            UUID second = accept(requests, collection, Files.writeString(input, "edition two"), "manual");
            await(scheduler, requests, ns, second, "REVIEW_REQUIRED");
            assertThrows(IllegalArgumentException.class, () -> work.decide(ns, second, hash, "alice", "ok", Decision.REJECT, "wrong"));
            assertThrows(IllegalArgumentException.class, () -> work.decide(ns, second, hash, "alice", "no", Decision.REJECT, " "));
            var rejected = work.decide(ns, second, hash, "alice", "no", Decision.REJECT, "missing annex");
            assertEquals(2, rejected.generation());
            assertEquals(rejected, work.review(ns, second));
            assertEquals(rejected, work.decide(ns, second, hash, "alice", "no", Decision.REJECT, "missing annex"));
            assertThrows(IllegalArgumentException.class, () -> work.review(ns + "-other", second));
            assertThrows(IllegalArgumentException.class, () -> work.approve(ns, second, hash, "alice"));
            var failed = requests.requireJob(ns, second);
            assertEquals("REVIEW_REJECTED", failed.errorCode());
            assertEquals(1, failed.dispatchSeq());
            assertTrue(requests.requireJob(ns, first).active());
            assertEquals(1, resumed.get());

            UUID stale = accept(requests, collection, Files.writeString(input, "edition three"), "manual");
            await(scheduler, requests, ns, stale, "REVIEW_REQUIRED");
            UUID next = accept(requests, collection, Files.writeString(input, "edition four"), "manual");
            await(scheduler, requests, ns, next, "REVIEW_REQUIRED");
            assertThrows(IllegalArgumentException.class, () -> work.approve(ns, stale, hash, "alice"));
            assertThrows(IllegalArgumentException.class, () -> work.decide(ns, stale, hash, "alice", "old", Decision.REJECT, "stale"));
            work.decide(ns, next, hash, "alice", "new", Decision.REJECT, "incomplete");
        }
    }

    @Test
    void recoversApprovedCheckpointAfterExhaustionWithoutChangingTheDecision() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var collection = new PostgresCollections(db).create(ns, "docs", "test", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        UUID id = accept(requests, collection, Files.writeString(data.resolve("a.md"), "a"), "manual");
        var attempts = new AtomicInteger();
        String hash = "b".repeat(64);
        try (var scheduler = DbSchedulerWorker.start(db, claim -> {
            var attempt = work.begin(claim);
            if (attempt == null) return;
            if (attempt.checkpoint() == null) {
                work.prepare(attempt, "test", "c".repeat(64), hash, 1, true);
            } else if (attempts.incrementAndGet() <= 3) {
                throw new IOException("temporary failure");
            } else {
                work.append(attempt, 0, List.of(new IndexedChunk("x", "a", "{}", List.of(1f, 0f, 0f))));
                work.publish(attempt);
            }
        })) {
            assertEquals("FROZEN", await(scheduler, requests, ns, id, "REVIEW_REQUIRED").stage());
            assertThrows(IllegalArgumentException.class, () -> work.retry(ns, id, "bad", "alice"));
            var approval = work.approve(ns, id, hash, "alice");
            assertEquals("INDEX_EXECUTION_FAILED", await(scheduler, requests, ns, id, "FAILED").errorCode());
            awaitQueueRemoval(db, id + ":2");
            assertEquals(3, work.retry(ns, id, "ok", "alice").dispatchSeq());
            assertEquals("PUBLISHED", await(scheduler, requests, ns, id, "PUBLISHED").stage());
            assertEquals(approval, work.approve(ns, id, hash, "alice"));
            assertEquals(4, attempts.get());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void reusesRealVectorsWithoutSharingSourcesCollectionsOrPurposes() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        var pipeline = new IndexPipeline(OcrProfile.disabled(), 2048, null, dev.docindex.api.ReviewPolicy.ALLOW_UNPAGED);
        var parser = DocIndexMain.processor(data.resolve("snapshots"), data.resolve("attempts"), pipeline);
        String endpoint = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        try (var transport = HttpClient.newHttpClient()) {
            var ollama = new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(60),
                    4 * 1024 * 1024, 16, 1);
            var model = ollama.probe(System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"));
            var collection = collections.create(ns, "docs", model.modelId(), model.digest(), model.dimensions());
            var other = collections.create(ns, "other", model.modelId(), model.digest(), model.dimensions());
            var processor = new IndexJobProcessor(work, parser, ollama, data, pipeline.version());
            try (var scheduler = DbSchedulerWorker.start(db, processor::execute)) {
                var text = Files.writeString(data.resolve("test.txt"), "A measured value 001.50 bar");
                for (String source : List.of("original", "duplicate")) {
                    UUID id = accept(requests, collection, text, source, pipeline);
                    assertTrue(await(scheduler, requests, ns, id, "PUBLISHED").active());
                }
                var hits = collections.search(collection, ollama.embed(model, List.of("value")).getFirst(), 3);
                assertEquals(2, hits.size());
                for (var hit : hits) {
                    var tokens = new ObjectMapper().readTree(hit.provenanceJson()).required("tokens");
                    assertEquals(hit.sourceKey().equals("duplicate"), tokens.required("cacheHit").asBoolean());
                }
                var hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                        .digest(hits.getFirst().content().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                var purpose = dev.docindex.store.postgres.PostgresEmbeddingCache.Purpose.DOCUMENT;
                var value = work.cache().lookup(collection, purpose, List.of(hash)).get(hash);
                assertEquals(model.dimensions(), value.vector().size());
                assertTrue(work.cache().lookup(other, purpose, List.of(hash)).isEmpty());
                var query = dev.docindex.store.postgres.PostgresEmbeddingCache.Purpose.QUERY;
                assertTrue(work.cache().lookup(collection, query, List.of(hash)).isEmpty());
                work.cache().rememberQuery(collection, hash, value);
                assertEquals(value, work.cache().lookup(collection, query, List.of(hash)).get(hash));
            }
        }
    }

    @Test
    void deadHeartbeatRecoveryFencesTheOldHandlerAndItsQueueCompletion() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var collection = new PostgresCollections(db).create(ns, "docs", "test", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        UUID id = accept(requests, collection, Files.writeString(data.resolve("dead.md"), "a"), "dead");
        var old = new AtomicReference<Attempt>();
        var replacement = new AtomicReference<Attempt>();
        var start = new CountDownLatch(1);
        var takeOver = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var first = DbSchedulerWorker.start(db, claim -> {
            old.set(work.begin(claim));
            start.countDown();
            release.await(25, TimeUnit.SECONDS);
        })) {
            first.dispatch(ns);
            assertTrue(start.await(8, TimeUnit.SECONDS));
            // Fault injection only: age the heartbeat. The actual scheduler performs recovery and repick.
            try (var conn = db.getConnection(); var stmt = conn.prepareStatement("""
                    UPDATE docindex_queue.scheduled_tasks SET last_heartbeat=now()-interval '10 minutes'
                    WHERE task_instance=? AND picked AND version=?
                    """)) {
                stmt.setString(1, id + ":1");
                stmt.setLong(2, old.get().claim().version());
                assertEquals(1, stmt.executeUpdate());
            }
            try (var second = DbSchedulerWorker.start(db, claim -> {
                var attempt = work.begin(claim);
                replacement.set(attempt);
                takeOver.countDown();
                finish.await(20, TimeUnit.SECONDS);
                work.prepare(attempt, "new", "b".repeat(64), "c".repeat(64), 1, true);
            })) {
                try {
                    assertTrue(takeOver.await(10, TimeUnit.SECONDS));
                    assertTrue(replacement.get().claim().version() > old.get().claim().version());
                    assertThrows(ClaimLost.class, () -> work.prepare(old.get(), "old", "a".repeat(64),
                            "d".repeat(64), 1, true));
                    assertThrows(ClaimLost.class, () -> work.failExhausted(old.get().claim()));
                    release.countDown();
                    first.close();
                    assertTrue(work.current(replacement.get()));
                    assertEquals("PICKED", requests.requireJob(ns, id).queueSnapshot());
                } finally {
                    finish.countDown();
                }
                assertEquals("new", await(second, requests, ns, id, "REVIEW_REQUIRED").artifactRef());
                awaitQueueRemoval(db, id + ":1");
                work.cancel(ns, id);
            }
        } finally {
            release.countDown();
            finish.countDown();
        }
    }

    @Test
    void invalidatesAlreadyStagedPublicationsOnDeleteCancelAndReplacement() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var profile = collections.create(ns, "docs", "test", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        for (String action : List.of("delete", "cancel", "update")) {
            var input = Files.writeString(data.resolve(action + ".md"), "version one");
            var job = accept(requests, profile, input, action);
            var staged = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            try (var worker = DbSchedulerWorker.start(db, claim -> {
                var attempt = work.begin(claim);
                if (attempt == null) return;
                if (attempt.checkpoint() == null) {
                    work.prepare(attempt, "staged", "b".repeat(64), "c".repeat(64), 1, true);
                } else {
                    work.append(attempt, 0, List.of(new IndexedChunk("x", "staged", "{}", List.of(1f, 0f, 0f))));
                    staged.countDown();
                    resume.await(15, TimeUnit.SECONDS);
                    work.publish(attempt);
                }
            })) {
                await(worker, requests, ns, job, "REVIEW_REQUIRED");
                work.approve(ns, job, "c".repeat(64), "test");
                worker.dispatch(ns);
                try {
                    assertTrue(staged.await(8, TimeUnit.SECONDS));
                    switch (action) {
                        case "delete" -> requests.delete(profile, action, "del");
                        case "cancel" -> work.cancel(ns, job);
                        case "update" -> accept(requests, profile, Files.writeString(input, "two"), action);
                    }
                } finally {
                    resume.countDown();
                }
                awaitQueueRemoval(db, job + ":2");
                assertEquals(action.equals("update") ? "SUPERSEDED" : "CANCELLED", requests.requireJob(ns, job).status());
                assertTrue(collections.search(profile, List.of(1f, 0f, 0f), 1).isEmpty());
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_PG_BIN", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void restoresAConsistentDatabaseAndArtifactSnapshotIntoANewDatabase(@TempDir Path storage) throws Exception {
        var admin = PostgresIngestIT.testDatabase();
        String source = "p3_src_" + UUID.randomUUID().toString().replace("-", "");
        String target = "p3_dst_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = admin.getConnection(); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + source);
            try {
                statement.execute("CREATE DATABASE " + target);
                try {
                    exerciseBackup(source, target, storage);
                } finally {
                    statement.execute("DROP DATABASE " + target);
                }
            } finally {
                statement.execute("DROP DATABASE " + source);
            }
        }
    }

    private void exerciseBackup(String source, String target, Path storage) throws Exception {
        var db = PostgresIngestIT.testDatabase();
        db.setDatabaseName(source);
        IndexDatabase.migrate(db);
        var restored = PostgresIngestIT.testDatabase();
        restored.setDatabaseName(target);
        try (var conn = restored.getConnection(); var extension = conn.createStatement()) {
            extension.execute("CREATE EXTENSION vector");
        }
        String ns = "test-" + UUID.randomUUID();
        Path bin = Path.of(System.getenv("DOCINDEX_TEST_PG_BIN"));
        Path archive = storage.resolve(source);
        Path destination = storage.resolve(target);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        var pipeline = IndexPipeline.DEFAULT;
        var parser = DocIndexMain.processor(data.resolve("snapshots"), data.resolve("attempts"), pipeline);
        String endpoint = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        try (var transport = HttpClient.newHttpClient()) {
            var ollama = new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(60),
                    4 * 1024 * 1024, 16, 1);
            var model = ollama.probe(System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"));
            var profile = new PostgresCollections(db).create(ns, "docs", model.modelId(), model.digest(), model.dimensions());
            var processor = new IndexJobProcessor(work, parser, ollama, data, pipeline.version());
            var file = Files.writeString(data.resolve("archive.txt"), "Original 001.50 bar");
            var id = accept(requests, profile, file, "manual");
            UUID pending;
            try (var scheduler = DbSchedulerWorker.start(db, processor::execute)) {
                var review = await(scheduler, requests, ns, id, "REVIEW_REQUIRED");
                work.approve(ns, id, review.qualityReportSha256(), "reviewer");
                await(scheduler, requests, ns, id, "PUBLISHED");
                pending = accept(requests, profile, Files.writeString(file, "New 002.50 bar"), "manual");
                await(scheduler, requests, ns, pending, "REVIEW_REQUIRED");
                awaitQueueRemoval(db, pending + ":1");
            }
            var keys = new dev.docindex.rag.jdbc.JdbcRagKeys(db,
                    dev.docindex.rag.EmbeddingModel.characterNgrams(128));
            keys.configureQuota(ns, "docs", 1, 45);
            keys.issue(ns, "docs", new dev.docindex.rag.jdbc.JdbcRagKeys.Policy(java.util.Set.of(
                    dev.docindex.rag.jdbc.JdbcRagIndex.Action.JOB_QUERY), java.util.Map.of()),
                    java.time.Instant.now().plusSeconds(900));
            var held = dev.docindex.rag.jdbc.JdbcRagKeys.reserveHost(db, ns, "docs", 0, 0);
            assertTrue(held != null);
            var backup = IndexBackup.backup(db, data, archive, bin);
            held.close();
            assertEquals(2, backup.generations());
            var quotaFile = archive.resolve("jdi_budget_v1.jsonl");
            var original = Files.readString(quotaFile);
            Files.writeString(quotaFile, "");
            assertThrows(IOException.class, () -> IndexBackup.restore(restored, destination, archive, bin));
            Files.writeString(quotaFile, original);
            requests.delete(profile, "manual", "delete");
            assertEquals(2, GenerationGc.run(db, data, profile.id(), 0, true).purged());
            var dump = archive.resolve("index.dump");
            var bytes = Files.readAllBytes(dump);
            Files.writeString(dump, "damaged");
            assertThrows(IOException.class, () -> IndexBackup.restore(restored, destination, archive, bin));
            assertFalse(Files.exists(destination));
            Files.write(dump, bytes);
            assertEquals(backup.files(), IndexBackup.restore(restored, destination, archive, bin).files());
            assertEquals(0, IndexDatabase.migrate(restored));
            try (var c = restored.getConnection(); var s = c.createStatement(); var row = s.executeQuery("""
                    SELECT (SELECT count(*) FROM jdi_grant_v1 WHERE revoked_at IS NOT NULL),
                           (SELECT count(*) FROM jdi_permit_v1),
                           (SELECT count(*) FROM jdi_budget_v1 WHERE concurrency_limit=1 AND rpm_limit=45)
                    """)) {
                assertTrue(row.next());
                assertEquals(1, row.getInt(1));
                assertEquals(0, row.getInt(2));
                assertEquals(1, row.getInt(3));
            }
            var jobs = new PostgresIngestRequests(restored);
            assertTrue(jobs.requireJob(ns, id).active());
            var restoredWork = new PostgresIndexWork(restored);
            assertEquals("reviewer", restoredWork.review(ns, id).actor());
            var query = ollama.embed(model, List.of("bar")).getFirst();
            var collections = new PostgresCollections(restored);
            assertTrue(collections.search(profile, query, 1).getFirst().content().contains("001.50"));
            var review = jobs.requireJob(ns, pending);
            assertEquals("REVIEW_REQUIRED", review.status());
            restoredWork.approve(ns, pending, review.qualityReportSha256(), "reviewer");
            var resumed = new IndexJobProcessor(restoredWork, DocIndexMain.processor(destination.resolve("snapshots"),
                    destination.resolve("attempts"), pipeline), ollama, destination, pipeline.version());
            // Fault injection in the isolated restore database only. Fail the last write of publish.
            try (var conn = restored.getConnection(); var stmt = conn.createStatement()) {
                stmt.execute("""
                        ALTER TABLE docindex.di_job ADD CONSTRAINT test_publish_rollback
                        CHECK (business_status <> 'PUBLISHED') NOT VALID
                        """);
                var rolledBack = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                try (var scheduler = DbSchedulerWorker.start(restored, claim -> {
                    try {
                        resumed.execute(claim);
                    } catch (java.sql.SQLException failure) {
                        if ("23514".equals(failure.getSQLState())) {
                            rolledBack.countDown();
                            release.await(10, TimeUnit.SECONDS);
                        }
                        throw failure;
                    }
                })) {
                    scheduler.dispatch(ns);
                    try {
                        assertTrue(rolledBack.await(15, TimeUnit.SECONDS));
                        assertTrue(jobs.requireJob(ns, id).active());
                        assertEquals("EMBEDDING", jobs.requireJob(ns, pending).stage());
                        assertTrue(collections.search(profile, query, 1).getFirst().content().contains("001.50"));
                        stmt.execute("ALTER TABLE docindex.di_job DROP CONSTRAINT test_publish_rollback");
                    } finally {
                        release.countDown();
                    }
                    assertTrue(await(scheduler, jobs, ns, pending, "PUBLISHED").active());
                }
            }
            assertTrue(collections.search(profile, query, 1).getFirst().content().contains("002.50"));
            assertThrows(IOException.class, () -> IndexBackup.restore(restored, destination, archive, bin));
        }
    }

    @Test
    void reviewAndDeleteSerializeAndTheOriginalHandlerCannotReopenTheJob() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String ns = "test-" + UUID.randomUUID();
        var collection = new PostgresCollections(db).create(ns, "docs", "test", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        UUID id = accept(requests, collection, Files.writeString(data.resolve("race.md"), "race"), "race");
        var release = new CountDownLatch(1);
        var old = new AtomicReference<Attempt>();
        String hash = "c".repeat(64);
        try (var scheduler = DbSchedulerWorker.start(db, claim -> {
            var attempt = work.begin(claim);
            old.set(attempt);
            work.prepare(attempt, "test", "b".repeat(64), hash, 1, true);
            release.await(15, TimeUnit.SECONDS);
        }); var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                await(scheduler, requests, ns, id, "REVIEW_REQUIRED");
                var start = new CountDownLatch(1);
                var approval = pool.submit(() -> {
                    start.await();
                    try {
                        return work.approve(ns, id, hash, "reviewer");
                    } catch (IllegalArgumentException stale) {
                        return null;
                    }
                });
                var deletion = pool.submit(() -> {
                    start.await();
                    return requests.delete(collection, "race", "delete");
                });
                start.countDown();
                var result = approval.get(10, TimeUnit.SECONDS);
                assertEquals(2, deletion.get(10, TimeUnit.SECONDS).revision());
                assertFalse(work.current(old.get()));
                var job = requests.requireJob(ns, id);
                assertEquals("CANCELLED", job.status());
                if (result == null) {
                    assertEquals(1, job.dispatchSeq());
                    assertThrows(IllegalArgumentException.class, () -> work.approve(ns, id, hash, "reviewer"));
                } else {
                    assertEquals(2, job.dispatchSeq());
                    assertEquals(result, work.approve(ns, id, hash, "reviewer"));
                    assertEquals("CLOSED", job.deliveryStatus());
                }
            } finally {
                release.countDown();
            }
            awaitQueueRemoval(db, id + ":1");
            assertFalse(requests.requireJob(ns, id).active());
        }
    }

    @Test
    void resumesTheDurableVectorCursorAndClosesAReplayedPublishedExecution() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String namespace = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var collection = collections.create(namespace, "docs", "test-model", "a".repeat(64), 3);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        var document = Files.writeString(data.resolve("manual.md"), "test paragraph");
        UUID jobId = accept(requests, collection, document, "manual");
        String reportHash = "b".repeat(64);
        var interruptedAfterBatch = new AtomicBoolean();
        var resumedAfterBatch = new AtomicInteger();
        var interruptedAfterPublish = new AtomicBoolean();
        var ignoredTerminalInvocation = new AtomicInteger();
        try (var scheduler = DbSchedulerWorker.start(db, claim -> {
            var attempt = work.begin(claim);
            if (attempt == null) {
                if (claim.jobId().equals(jobId)) {
                    ignoredTerminalInvocation.incrementAndGet();
                }
                return;
            }
            if (attempt.checkpoint() == null) {
                work.prepare(attempt, "test-artifact", "c".repeat(64), reportHash, 2, true);
                return;
            }
            String text = "generation " + attempt.generation();
            var first = List.of(new IndexedChunk("first", text, "{}", List.of(1f, 0f, 0f)));
            int cursor = attempt.checkpoint().completedChunks();
            if (cursor == 0) {
                var staleClaim = new Claim(claim.jobId(), claim.instanceId(), claim.pickedBy(), claim.version() - 1);
                var staleAttempt = new Attempt(staleClaim, attempt.token(), attempt.sourceId(), attempt.generation(),
                        attempt.collection(), attempt.input(), attempt.checkpoint(), attempt.pipelineHash());
                assertThrows(ClaimLost.class, () -> work.append(staleAttempt, 0, first));
                assertTrue(work.append(attempt, 0, first));
                if (claim.jobId().equals(jobId) && interruptedAfterBatch.compareAndSet(false, true)) {
                    throw new IOException("Injected failure after the vector batch and its cursor committed");
                }
            } else {
                assertEquals(1, cursor);
                resumedAfterBatch.incrementAndGet();
                assertThrows(IllegalStateException.class, () -> work.append(attempt, 0, first));
            }
            assertThrows(IllegalStateException.class, () -> work.publish(attempt));
            var visible = collections.search(collection, List.of(1f, 0f, 0f), 5);
            if (attempt.generation() == 1) {
                assertTrue(visible.isEmpty());
            } else {
                assertEquals(List.of("generation 1", "generation 1"), visible.stream().map(hit -> hit.content()).toList());
            }
            var second = List.of(new IndexedChunk("second", "generation 1", "{}", List.of(0f, 1f, 0f)));
            assertTrue(work.append(attempt, 1, second));
            work.publish(attempt);
            if (claim.jobId().equals(jobId) && interruptedAfterPublish.compareAndSet(false, true)) {
                throw new IOException("Injected failure after publication and before queue acknowledgement");
            }
        })) {
            var review = await(scheduler, requests, namespace, jobId, "REVIEW_REQUIRED");
            assertEquals(reportHash, review.qualityReportSha256());
            assertThrows(IllegalArgumentException.class, () -> work.approve(namespace, jobId, "0".repeat(64), "test"));
            var accepted = work.approve(namespace, jobId, reportHash, "test");
            assertEquals(2, accepted.dispatchSeq());
            assertEquals(accepted, work.approve(namespace, jobId, reportHash, "test"));
            assertTrue(await(scheduler, requests, namespace, jobId, "PUBLISHED").active());
            awaitQueueRemoval(db, jobId + ":2");
            assertTrue(interruptedAfterBatch.get());
            assertTrue(interruptedAfterPublish.get());
            assertEquals(1, resumedAfterBatch.get());
            assertEquals(1, ignoredTerminalInvocation.get());
            var hits = collections.search(collection, List.of(1f, 0f, 0f), 5);
            assertEquals(List.of("generation 1", "generation 1"), hits.stream().map(hit -> hit.content()).toList());

            Files.writeString(document, "updated test paragraph");
            UUID replacement = accept(requests, collection, document, "manual");
            await(scheduler, requests, namespace, replacement, "REVIEW_REQUIRED");
            work.approve(namespace, replacement, reportHash, "test");
            assertTrue(await(scheduler, requests, namespace, replacement, "PUBLISHED").active());
            assertFalse(requests.requireJob(namespace, jobId).active());
            assertEquals(List.of("generation 2", "generation 1"), collections.search(collection, List.of(1f, 0f, 0f), 5)
                    .stream().map(hit -> hit.content()).toList());
        }
        try (var connection = db.getConnection(); var query = connection.prepareStatement(
                "SELECT count(*), count(DISTINCT payload) FROM docindex.di_chunk_revision WHERE collection_id=?")) {
            query.setObject(1, collection.id());
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(4, rows.getInt(1));
                assertEquals(3, rows.getInt(2));
            }
        }
        requests.delete(collection, "manual", "remove");
        requests.delete(collection, "manual", "remove");
        try (var connection = db.getConnection(); var query = connection.prepareStatement("""
                SELECT blocks_kept, blocks_added, blocks_removed FROM docindex.di_publication_delta d
                JOIN docindex.di_source s ON s.id=d.source_id WHERE s.collection_id=? ORDER BY d.revision
                """)) {
            query.setObject(1, collection.id());
            try (var rows = query.executeQuery()) {
                for (var expected : List.of(List.of(0, 2, 0), List.of(1, 1, 1), List.of(0, 0, 2))) {
                    assertTrue(rows.next());
                    assertEquals(expected, List.of(rows.getInt(1), rows.getInt(2), rows.getInt(3)));
                }
                assertFalse(rows.next());
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void publishesTextFormatsWithTheirOriginalValues() throws Exception {
        Files.writeString(data.resolve("values.txt"), "Temperature reading -003.50 °C\n");
        Files.writeString(data.resolve("percent.md"), "# 公式\n\n$$x^2+y^2$$\n\n验证 12.75%");
        Files.writeString(data.resolve("grid.html"), """
                <html><head><meta charset="utf-8"></head><body>
                <h1>仪表</h1><p>核对原始读数 0008.60 bar</p></body></html>
                """);
        Files.writeString(data.resolve("readings.csv"),
                "编号,说明,结果\r\n0007,\"第一行\n第二行\",001.50 bar\r\n0008,备用,12.75%\r\n");
        publishAndFind(IndexPipeline.DEFAULT, List.of(
                new Evidence("Temperature reading", "values.txt", "-003.50"),
                new Evidence("验证 12.75%", "percent.md", "12.75%"),
                new Evidence("核对原始读数", "grid.html", "0008.60 bar"),
                new Evidence("第一行 第二行", "readings.csv", "001.50 bar")));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_OCR_TESSDATA_DIR", matches = ".+")
    void publishesImagesScansAndMixedPdfWithLocalOcr() throws Exception {
        var files = List.of("p0b-ocr-zh.png", "p1-ocr-zh.jpg", "p1-pdf-scan.pdf", "p1-pdf-mixed.pdf");
        for (var file : files) {
            try (var original = getClass().getResourceAsStream("/fixtures/" + file)) {
                Files.copy(java.util.Objects.requireNonNull(original, file), data.resolve(file));
            }
        }
        publishAndFind(IndexPipeline.fromEnvironment(), files.stream()
                .map(file -> new Evidence("原生文档解析验证 001.50 bar", file, "001.50 bar")).toList());
    }

    private void publishAndFind(IndexPipeline pipeline, List<Evidence> samples) throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String namespace = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        var parser = DocIndexMain.processor(data.resolve("snapshots"), data.resolve("attempts"), pipeline);
        String endpoint = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        try (var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var ollama = new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(60),
                    4 * 1024 * 1024, 16, 1);
            var model = ollama.probe(System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"));
            var collection = collections.create(namespace, "docs", model.modelId(), model.digest(), model.dimensions(),
                    ollama.contextLength(model));
            assertEquals(collection, collections.require(namespace, "docs"));
            var processor = new IndexJobProcessor(work, parser, ollama, data, pipeline.version());
            try (var scheduler = DbSchedulerWorker.start(db, processor::execute)) {
                for (var sample : samples) {
                    String file = sample.sourceKey();
                    UUID job = accept(requests, collection, data.resolve(file), file, pipeline);
                    var review = await(scheduler, requests, namespace, job, "REVIEW_REQUIRED");
                    assertFalse(review.active());
                    var output = data.resolve("artifacts").resolve(review.artifactRef());
                    var ir = new ObjectMapper().readTree(output.resolve("parsed.json").toFile());
                    assertEquals(review.sourceId().toString(), ir.required("scope").required("sourceId").asText());
                    assertEquals(review.generation(), ir.required("scope").required("generation").asLong());
                    assertEquals(pipeline.parserProfile(), ir.required("parserProfile").asText());
                    work.approve(namespace, job, review.qualityReportSha256(), "test");
                    assertTrue(await(scheduler, requests, namespace, job, "PUBLISHED").active(), file);
                    assertEvidence(collections, collection, ollama, model, sample);
                }
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void onlyPublishesPermittedWarningsAndRecordsPolicyApproval() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String namespace = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        var pipeline = new IndexPipeline(OcrProfile.disabled(), 2048, null, dev.docindex.api.ReviewPolicy.ALLOW_UNPAGED);
        assertFalse(pipeline.version().equals(IndexPipeline.DEFAULT.version()));
        var parser = DocIndexMain.processor(data.resolve("snapshots"), data.resolve("attempts"), pipeline);
        String endpoint = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        try (var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var ollama = new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(60),
                    4 * 1024 * 1024, 16, 1);
            var model = ollama.probe(System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"));
            var collection = collections.create(namespace, "docs", model.modelId(), model.digest(), model.dimensions());
            var processor = new IndexJobProcessor(work, parser, ollama, data, pipeline.version());
            try (var scheduler = DbSchedulerWorker.start(db, processor::execute)) {
                var text = Files.writeString(data.resolve("sample.txt"), "Recorded value 001.50 bar");
                UUID job = accept(requests, collection, text, "sample", pipeline);
                assertTrue(await(scheduler, requests, namespace, job, "PUBLISHED").active());
                var decision = work.review(namespace, job);
                assertEquals("system:quality-gate", decision.actor());
                assertEquals("ALLOW_UNPAGED", decision.reason());
                var query = ollama.embed(model, List.of("Recorded value")).getFirst();
                var hit = collections.search(collection, query, 1).getFirst();
                assertTrue(hit.provenanceJson().contains("PASS_WITH_WARNINGS"));
                assertTrue(hit.provenanceJson().contains("ORIGINAL_PAGE_COVERAGE_UNKNOWN"));

                var graphic = Path.of(getClass().getResource("/fixtures/p1-slides-graphic.pptx").toURI());
                UUID blocked = accept(requests, collection, graphic, "sample", pipeline);
                var failed = await(scheduler, requests, namespace, blocked, "FAILED");
                assertEquals("DOCUMENT_QUALITY_FAILED", failed.errorCode());
                assertThrows(IllegalArgumentException.class, () -> work.review(namespace, blocked));
                assertTrue(requests.requireJob(namespace, job).active());
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void keepsPublishedIndexWhenParserDiesAfterWritingAValidResponse() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String namespace = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        var parser = DocIndexMain.processor(data.resolve("snapshots"), data.resolve("attempts"), IndexPipeline.DEFAULT);
        String endpoint = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        try (var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var ollama = new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(60),
                    4 * 1024 * 1024, 16, 1);
            var model = ollama.probe(System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"));
            var collection = collections.create(namespace, "docs", model.modelId(), model.digest(), model.dimensions());
            var processor = new IndexJobProcessor(work, parser, ollama, data, IndexPipeline.DEFAULT.version());
            var broken = new IndexJobProcessor(work, crashingProcessor(), ollama, data, IndexPipeline.DEFAULT.version());
            var crash = new AtomicBoolean();
            var attempts = new AtomicInteger();
            try (var scheduler = DbSchedulerWorker.start(db, claim -> {
                if (crash.get()) {
                    attempts.incrementAndGet();
                    broken.execute(claim);
                } else {
                    processor.execute(claim);
                }
            })) {
                String source = "stable.txt";
                var input = Files.writeString(data.resolve(source), "Published pressure 001.50 bar");
                UUID first = accept(requests, collection, input, source);
                var review = await(scheduler, requests, namespace, first, "REVIEW_REQUIRED");
                work.approve(namespace, first, review.qualityReportSha256(), "test");
                assertTrue(await(scheduler, requests, namespace, first, "PUBLISHED").active());
                awaitQueueRemoval(db, first + ":2");

                crash.set(true);
                Files.writeString(input, "Invalid replacement 999.00 bar");
                UUID replacement = accept(requests, collection, input, source);
                var failed = await(scheduler, requests, namespace, replacement, "FAILED");
                assertEquals("INDEX_EXECUTION_FAILED", failed.errorCode());
                assertEquals(3, attempts.get());
                try (var files = Files.walk(data.resolve("crashing"))) {
                    assertEquals(3, files.filter(path -> path.endsWith("result.json")).count());
                }
                assertEquals(0, failed.completedChunks());
                assertFalse(failed.active());
                assertTrue(requests.requireJob(namespace, first).active());
                var vector = ollama.embed(model, List.of("pressure")).getFirst();
                var hits = collections.search(collection, vector, 5);
                assertEquals(1, hits.size());
                assertTrue(hits.getFirst().content().contains("001.50 bar"));
                assertEquals(1, hits.getFirst().generation());
                awaitQueueRemoval(db, replacement + ":1");
            }
        }
    }

    private dev.docindex.core.parser.LocalDocumentProcessor crashingProcessor() {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path executable = Files.exists(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        var classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = List.of(executable.toString(), "-cp", classpath, CrashingWorker.class.getName());
        var forked = new dev.docindex.core.parser.ForkedTextParser(command, data.resolve("crashing"),
                Duration.ofSeconds(20), 4096, 16384);
        return new dev.docindex.core.parser.LocalDocumentProcessor(
                new LocalInputSnapshotStore(data.resolve("snapshots"), 16384), forked, 2048);
    }

    public static final class CrashingWorker {
        public static void main(String[] args) throws IOException {
            dev.docindex.core.parser.TextParserWorker.run(Path.of("").toAbsolutePath(), Files::readString);
            Runtime.getRuntime().halt(17);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void indexesRealDocxPdfAndSlidesAfterReview() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String namespace = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        var parser = DocIndexMain.processor(data.resolve("snapshots"), data.resolve("attempts"), IndexPipeline.DEFAULT);
        String endpoint = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        try (var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var ollama = new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(60),
                    4 * 1024 * 1024, 16, 1);
            var model = ollama.probe(System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"));
            var collection = collections.create(namespace, "docs", model.modelId(), model.digest(), model.dimensions());
            var processor = new IndexJobProcessor(work, parser, ollama, data, IndexPipeline.DEFAULT.version());
            try (var scheduler = DbSchedulerWorker.start(db, processor::execute)) {
                for (String fixture : List.of("p0a-sample.docx", "p0b-digital.pdf", "p1-slides-ordered.pptx")) {
                    UUID job = acceptFixture(requests, collection, fixture, fixture);
                    var review = await(scheduler, requests, namespace, job, "REVIEW_REQUIRED");
                    assertTrue(review.chunkCount() > 0);
                    assertTrue(Files.isRegularFile(data.resolve("artifacts").resolve(review.artifactRef())
                            .resolve("quality-report.json")));
                    work.approve(namespace, job, review.qualityReportSha256(), "test");
                    assertTrue(await(scheduler, requests, namespace, job, "PUBLISHED").active());
                }
                for (var item : List.of(
                        new Evidence("Word 样本的原生解析验证标题是什么？", "p0a-sample.docx", "JDocIndex P0A Native Smoke"),
                        new Evidence("原生文档解析验证", "p0a-sample.docx", "原生文档解析验证"),
                        new Evidence("哪份文档带有中文解析验证段落？", "p0a-sample.docx", "原生文档解析验证"),
                        new Evidence("What is the PDF smoke test title?", "p0b-digital.pdf", "JDocIndex PDF native smoke"),
                        new Evidence("What is the rated pressure?", "p0b-digital.pdf", "001.50 bar"),
                        new Evidence("What precision instruction is given?", "p0b-digital.pdf", "numeric precision"))) {
                    assertEvidence(collections, collection, ollama, model, item);
                }
                var query = ollama.embed(model, List.of("隐藏页的校验值")).getFirst();
                String source = "p1-slides-ordered.pptx";
                UUID updated = acceptFixture(requests, collection, "p1-slides-reordered.pptx", source);
                var pending = await(scheduler, requests, namespace, updated, "REVIEW_REQUIRED");
                assertSlideHit(collections, collection, query, source, 2);
                work.approve(namespace, updated, pending.qualityReportSha256(), "test");
                assertTrue(await(scheduler, requests, namespace, updated, "PUBLISHED").active());
                assertSlideHit(collections, collection, query, source, 3);

                String workbook = "measurements.xlsx";
                UUID accepted = acceptFixture(requests, collection, "p1-sheets-empty.xlsx", workbook);
                var verified = await(scheduler, requests, namespace, accepted, "REVIEW_REQUIRED");
                work.approve(namespace, accepted, verified.qualityReportSha256(), "test");
                assertTrue(await(scheduler, requests, namespace, accepted, "PUBLISHED").active());
                var sheetQuery = ollama.embed(model, List.of("复核码 002.70")).getFirst();
                var sheetHit = collections.search(collection, sheetQuery, 10).stream()
                        .filter(hit -> workbook.equals(hit.sourceKey()) && hit.content().contains("002.70"))
                        .findFirst().orElseThrow();
                var sourceRange = new ObjectMapper().readTree(sheetHit.provenanceJson()).required("sourceRanges").get(0);
                var sheetRef = sourceRange.required("xlsxSheet");
                assertEquals(1, sourceRange.required("xlsxTableRows").required("firstRow").asInt());
                assertEquals(2, sourceRange.required("xlsxTableRows").required("lastRow").asInt());
                assertEquals("审计", sheetRef.required("name").asText());
                assertEquals(3, sheetRef.required("position").asInt());
                assertEquals("HIDDEN", sheetRef.required("visibility").asText());
                UUID incomplete = acceptFixture(requests, collection, "p1-sheets-formula-only.xlsx", workbook);
                var failed = await(scheduler, requests, namespace, incomplete, "FAILED");
                assertEquals("DOCUMENT_QUALITY_FAILED", failed.errorCode());
                assertThrows(IllegalArgumentException.class,
                        () -> work.approve(namespace, incomplete, failed.qualityReportSha256(), "test"));
                assertTrue(requests.requireJob(namespace, accepted).active());

                String pdf = "p0b-digital.pdf";
                byte[] bytes = Files.readAllBytes(data.resolve(pdf));
                Path truncated = Files.write(data.resolve("broken.pdf"), java.util.Arrays.copyOf(bytes, 64));
                UUID broken = accept(requests, collection, truncated, pdf);
                assertEquals("DOCUMENT_PARSE_FAILED", await(scheduler, requests, namespace, broken, "FAILED").errorCode());
                UUID locked = acceptFixture(requests, collection, "p1-pdf-locked.pdf", pdf);
                assertEquals("PDF_PASSWORD_REQUIRED", await(scheduler, requests, namespace, locked, "FAILED").errorCode());
                UUID noOcr = acceptFixture(requests, collection, "p0b-ocr-zh.png", pdf);
                assertEquals("OCR_NOT_CONFIGURED", await(scheduler, requests, namespace, noOcr, "FAILED").errorCode());
                for (var id : List.of(broken, locked, noOcr)) {
                    var rejected = requests.requireJob(namespace, id);
                    assertFalse(rejected.active());
                    assertEquals(0, rejected.chunkCount());
                    org.junit.jupiter.api.Assertions.assertNull(rejected.artifactRef());
                }
                assertEvidence(collections, collection, ollama, model,
                        new Evidence("What is the rated pressure?", pdf, "001.50 bar"));
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
    void preservesPublishedValuesAfterQualityAndModelLengthFailures() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        String namespace = "test-" + UUID.randomUUID();
        var collections = new PostgresCollections(db);
        var requests = new PostgresIngestRequests(db);
        var work = new PostgresIndexWork(db);
        var parser = DocIndexMain.processor(data.resolve("snapshots"), data.resolve("attempts"), IndexPipeline.DEFAULT);
        String endpoint = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        try (var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var ollama = new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(60),
                    4 * 1024 * 1024, 16, 1);
            var model = ollama.probe(System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"));
            var collection = collections.create(namespace, "docs", model.modelId(), model.digest(), model.dimensions());
            var processor = new IndexJobProcessor(work, parser, ollama, data, IndexPipeline.DEFAULT.version());
            try (var scheduler = DbSchedulerWorker.start(db, processor::execute)) {
                String budget = "budget.xlsx";
                UUID cached = acceptFixture(requests, collection, "p1-sheets-mixed-formula-cached.xlsx", budget);
                var cachedReview = await(scheduler, requests, namespace, cached, "REVIEW_REQUIRED");
                work.approve(namespace, cached, cachedReview.qualityReportSha256(), "test");
                assertTrue(await(scheduler, requests, namespace, cached, "PUBLISHED").active());
                UUID uncached = acceptFixture(requests, collection, "p1-sheets-mixed-formula-uncached.xlsx", budget);
                var missing = await(scheduler, requests, namespace, uncached, "FAILED");
                assertEquals("DOCUMENT_QUALITY_FAILED", missing.errorCode());
                assertThrows(IllegalArgumentException.class,
                        () -> work.approve(namespace, uncached, missing.qualityReportSha256(), "test"));
                assertTrue(requests.requireJob(namespace, cached).active());
                var costQuery = ollama.embed(model, List.of("含税价")).getFirst();
                assertTrue(collections.search(collection, costQuery, 16).stream()
                        .anyMatch(hit -> budget.equals(hit.sourceKey()) && hit.content().contains("27.5")));
                if ("all-minilm:22m".equals(model.modelId())) {
                    UUID longer = acceptFixture(requests, collection, "p1-sheets-long-table.xlsx", budget);
                    var review = await(scheduler, requests, namespace, longer, "REVIEW_REQUIRED");
                    var chunks = data.resolve("artifacts").resolve(review.artifactRef()).resolve("chunks.jsonl");
                    byte[] approvedText = Files.readAllBytes(chunks);
                    work.approve(namespace, longer, review.qualityReportSha256(), "test");
                    var oversized = await(scheduler, requests, namespace, longer, "FAILED");
                    assertEquals("EMBEDDING_INPUT_TOO_LONG", oversized.errorCode());
                    assertEquals(0, oversized.completedChunks());
                    assertArrayEquals(approvedText, Files.readAllBytes(chunks));
                    awaitQueueRemoval(db, longer + ":" + oversized.dispatchSeq());
                    assertTrue(requests.requireJob(namespace, cached).active());
                    assertTrue(collections.search(collection, costQuery, 16).stream()
                            .anyMatch(hit -> budget.equals(hit.sourceKey()) && hit.content().contains("27.5")));
                }
            }
        }
    }

    private static void assertSlideHit(PostgresCollections collections, CollectionProfile collection,
                                       List<Float> query, String source, int slide) throws Exception {
        var hits = collections.search(collection, query, 5).stream()
                .filter(row -> row.sourceKey().equals(source) && row.content().contains("12.75%")).toList();
        assertEquals(1, hits.size());
        var provenance = new ObjectMapper().readTree(hits.getFirst().provenanceJson());
        assertEquals(slide, provenance.required("sourceRanges").get(0).required("pptxSlide").asInt());
    }

    private UUID acceptFixture(PostgresIngestRequests requests, CollectionProfile collection, String fixture,
                               String key) throws Exception {
        Path input = data.resolve(fixture);
        try (var original = getClass().getResourceAsStream("/fixtures/" + fixture)) {
            if (original == null) {
                throw new IOException("Missing real document fixture: " + fixture);
            }
            Files.copy(original, input);
        }
        return accept(requests, collection, input, key);
    }

    private UUID accept(PostgresIngestRequests requests, CollectionProfile collection, Path input, String key)
            throws Exception {
        return accept(requests, collection, input, key, IndexPipeline.DEFAULT);
    }

    private UUID accept(PostgresIngestRequests requests, CollectionProfile collection, Path input, String key,
                        IndexPipeline pipeline) throws Exception {
        Path root = data.resolve("snapshots");
        var snapshot = new LocalInputSnapshotStore(root, dev.docindex.app.jdbc.JobArtifacts.maxInputBytes()).capture(input);
        return requests.accept(collection, key, UUID.randomUUID().toString(), root, snapshot,
                pipeline.version()).result().jobId();
    }

    private static JobInfo await(DbSchedulerWorker worker, PostgresIngestRequests requests, String namespace,
                                 UUID jobId, String expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        JobInfo state;
        do {
            worker.dispatch(namespace);
            state = requests.requireJob(namespace, jobId);
            if (state.status().equals(expected)) {
                return state;
            }
            if (state.status().equals("FAILED") || state.status().equals("SUPERSEDED")) {
                fail("Unexpected terminal job status: " + state.status() + " " + state.errorCode());
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        return fail("Timed out waiting for " + expected + ". Last state: " + state.status());
    }

    private static void awaitQueueRemoval(PGSimpleDataSource db, String instanceId) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        do {
            try (var connection = db.getConnection(); var query = connection.prepareStatement("""
                    SELECT 1 FROM docindex_queue.scheduled_tasks WHERE task_name = ? AND task_instance = ?
                    """)) {
                query.setString(1, PostgresIndexWork.TASK_NAME);
                query.setString(2, instanceId);
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) {
                        return;
                    }
                }
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        fail("Terminal scheduler execution remained queued");
    }

    private static void assertEvidence(PostgresCollections collections, CollectionProfile collection,
                                       OllamaEmbeddingClient ollama, OllamaEmbeddingClient.Profile model,
                                       Evidence item) throws Exception {
        var vector = ollama.embed(model, List.of(item.query())).getFirst();
        assertTrue(collections.search(collection, vector, 5).stream()
                .anyMatch(hit -> hit.sourceKey().equals(item.sourceKey())
                        && hit.provenanceJson().contains("MARKDOWN_UTF16")
                        && (hit.content().contains(item.evidence()) || hit.provenanceJson().contains(item.evidence()))),
                item.query());
    }

    private record Evidence(String query, String sourceKey, String evidence) {
    }
}
