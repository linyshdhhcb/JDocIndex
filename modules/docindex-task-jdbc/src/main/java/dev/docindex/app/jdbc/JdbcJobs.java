package dev.docindex.app.jdbc;

import dev.docindex.rag.jdbc.internal.ScanVector;
import static dev.docindex.app.internal.MigrationSql.*;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.rag.jdbc.JdbcRagIndex.Projection;
import dev.docindex.rag.jdbc.JdbcRagIndex.ChunkKey;
import dev.docindex.api.InputSnapshot;
import dev.docindex.core.parser.FrozenIndexDocument;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex.Action;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/**
 * Host-driven durable worker. The job row is the transactional queue entry.
 * Use a dedicated database and private shared artifact directory for all workers.
 */
public final class JdbcJobs {
    public record Status(UUID id, String source, long generation, String state, String artifact,
                         String qualityHash, int completed, int total, String reviewer) {}
    public record Hit(String source, UUID job, DocumentChunk chunk, double cosine) {}
    private record Task(Status status, String ref, String name, long size, String hash, String pipeline,
                        String manifest, UUID token) {}
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DataSource db;
    final String ns, collection;
    public final String scope;
    private final Path root, snapshots, artifacts;
    private final TaskSettings.Options options;
    private final EmbeddingModel model;

    public JdbcJobs(DataSource db, Path directory, String namespace, String collection, TaskSettings.Options options,
             EmbeddingModel model) {
        this(db, directory, namespace, collection, options, model, null, null);
    }

    private final JdbcRagKeys.Session session;
    private final Integer maxTokens;

    public JdbcJobs(DataSource db, Path directory, String namespace, String collection, TaskSettings.Options options,
                     EmbeddingModel model, JdbcRagKeys.Session session, Integer maxTokens) {
        this(db, directory, namespace, collection, options, model, session, maxTokens, new ScanCache());
    }

    private final ScanCache scans;

    JdbcJobs(DataSource db, Path directory, String namespace, String collection, TaskSettings.Options options,
             EmbeddingModel model, JdbcRagKeys.Session session, Integer maxTokens, ScanCache scans) {
        this.scans = scans;
        this.maxTokens = maxTokens;
        this.session = session;
        this.db = Objects.requireNonNull(db);
        this.ns = key(namespace);
        this.collection = key(collection);
        this.options = Objects.requireNonNull(options);
        this.model = Objects.requireNonNull(model);
        if (IndexPipeline.structuredText() && !"char-bigram-v1".equals(model.identity())) {
            throw new IllegalArgumentException("Structured evidence requires local character embeddings");
        }
        this.scope = TaskSnapshot.scope(ns, collection);
        root = directory.toAbsolutePath().normalize();
        snapshots = root.resolve("snapshots");
        artifacts = root.resolve("artifacts");
    }

    private static String key(String value) {
        if (value.isBlank() || value.length() > 256 || !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(value))
            throw new IllegalArgumentException("invalid identifier");
        return value;
    }

    private RequestLease admit(String operation) throws SQLException {
        int cost = JdbcRagKeys.operationCost(operation);
        int concurrent = Integer.parseInt(System.getenv().getOrDefault("DOCINDEX_COLLECTION_CONCURRENCY", "0"));
        int rpm = Integer.parseInt(System.getenv().getOrDefault("DOCINDEX_COLLECTION_RPM", "0"));
        var permit = session == null ? JdbcRagKeys.reserveHost(db, ns, collection, concurrent, rpm, cost)
                : session.reserve(ns, collection, concurrent, rpm, cost);
        if (permit == null) throw new SQLException("COLLECTION_LIMIT", "53000");
        return new RequestLease(permit);
    }

    public static void install(DataSource db) throws SQLException {
        JdbcRagKeys.install(db);
        try (var c = db.getConnection(); var s = c.createStatement()) {
            s.setQueryTimeout(30);
            s.execute("CREATE TABLE IF NOT EXISTS jdi_request_lock_v1 (bucket INTEGER PRIMARY KEY)");
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_profile_v1 (
                  scope_id VARCHAR(530) PRIMARY KEY, model_id TEXT NOT NULL, dimensions INTEGER NOT NULL)
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_head_v1 (
                  scope_id VARCHAR(530) NOT NULL, src VARCHAR(256) NOT NULL, generation BIGINT NOT NULL,
                  active_id UUID, PRIMARY KEY(scope_id,src))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_job_v1 (
                  id UUID PRIMARY KEY, scope_id VARCHAR(530) NOT NULL, src VARCHAR(256) NOT NULL,
                  generation BIGINT NOT NULL, request_id VARCHAR(256) NOT NULL, stage VARCHAR(32) NOT NULL,
                  input_ref TEXT, input_name TEXT, input_size BIGINT, input_hash CHAR(64), pipeline TEXT,
                  artifact TEXT, manifest CHAR(64), quality CHAR(64), reviewer VARCHAR(256),
                  completed INTEGER DEFAULT 0 NOT NULL, total INTEGER DEFAULT 0 NOT NULL,
                  claim UUID, lease_end TIMESTAMP WITH TIME ZONE,
                  created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
                  UNIQUE(scope_id,request_id), UNIQUE(scope_id,src,generation))
                """);
            s.execute("CREATE INDEX IF NOT EXISTS jdi_ready_v1 ON jdi_job_v1(scope_id,stage,created_at)");
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_entry_v1 (
                  job_id UUID NOT NULL REFERENCES jdi_job_v1(id), seq INTEGER NOT NULL,
                  chunk_json TEXT NOT NULL, embedding BYTEA NOT NULL, PRIMARY KEY(job_id,seq))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_catalog_v1 (
                  scope_id VARCHAR(530) PRIMARY KEY, ns VARCHAR(256) NOT NULL, collection_name VARCHAR(256) NOT NULL,
                  profile TEXT NOT NULL, UNIQUE(ns,collection_name))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_action_v1 (
                  job_id UUID NOT NULL REFERENCES jdi_job_v1(id), kind VARCHAR(16) NOT NULL,
                  request_id VARCHAR(256) NOT NULL, actor VARCHAR(256) NOT NULL, report CHAR(64),
                  reason TEXT, seq BIGINT NOT NULL, created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
                  PRIMARY KEY(job_id,kind,request_id), UNIQUE(job_id,seq))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_origin_v1 (
                  scope_id VARCHAR(530) NOT NULL, src VARCHAR(256) NOT NULL, source_id UUID NOT NULL,
                  last_generation BIGINT NOT NULL, PRIMARY KEY(scope_id,src))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_alias_v1 (
                  scope_id VARCHAR(530) NOT NULL, operation VARCHAR(16) NOT NULL, request_id VARCHAR(256) NOT NULL,
                  job_id UUID NOT NULL REFERENCES jdi_job_v1(id), result VARCHAR(16) NOT NULL,
                  PRIMARY KEY(scope_id,operation,request_id))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_scan_v1 (
                  scan_scope CHAR(64) NOT NULL, src VARCHAR(256) NOT NULL, generation BIGINT NOT NULL,
                  scan_id UUID NOT NULL, PRIMARY KEY(scan_scope,src))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_task_generation_v1 (
                  scope_id VARCHAR(530) PRIMARY KEY, tag UUID NOT NULL)
                """);
            s.execute("""
                MERGE INTO jdi_task_generation_v1 g USING jdi_profile_v1 p ON g.scope_id=p.scope_id
                WHEN NOT MATCHED THEN INSERT (scope_id,tag) VALUES (p.scope_id,RANDOM_UUID())
                """);
            for (String counter : List.of("blocks_kept", "blocks_added", "blocks_removed"))
                s.execute("ALTER TABLE jdi_job_v1 ADD COLUMN IF NOT EXISTS " + counter + " INTEGER");
            s.execute("ALTER TABLE jdi_job_v1 ADD COLUMN IF NOT EXISTS retired_at TIMESTAMP WITH TIME ZONE");
            s.execute("ALTER TABLE jdi_job_v1 ADD COLUMN IF NOT EXISTS artifact_source TEXT");
            s.execute("ALTER TABLE jdi_entry_v1 ADD COLUMN IF NOT EXISTS provenance TEXT");
            s.execute("CREATE TABLE IF NOT EXISTS jdi_payload_v1 (hash CHAR(64) PRIMARY KEY, data BYTEA NOT NULL)");
            s.execute("ALTER TABLE jdi_entry_v1 ADD COLUMN IF NOT EXISTS payload CHAR(64) REFERENCES jdi_payload_v1(hash)");
            s.execute("CREATE INDEX IF NOT EXISTS jdi_payload_refs ON jdi_entry_v1(payload)");
            if (!c.getAutoCommit()) c.commit();
        }
    }

    @FunctionalInterface interface Tx<T> { T execute(Connection c) throws SQLException; }

    <T> T tx(Tx<T> task) throws SQLException {
        try (var c = db.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            c.setAutoCommit(false);
            try {
                T value = task.execute(c);
                RequestLease.beforeCommit(db, c);
                c.commit();
                return value;
            } catch (SQLException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException failure) { e.addSuppressed(failure); }
                throw e;
            }
        }
    }

    public void profile(Connection c, boolean create) throws SQLException {
        try (var s = sql(c, "SELECT model_id,dimensions FROM jdi_profile_v1 WHERE scope_id=?", scope);
             var r = s.executeQuery()) {
            if (r.next()) {
                if (!model.identity().equals(r.getString(1)) || model.dimensions() != r.getInt(2))
                    throw new IllegalStateException("model profile mismatch");
                return;
            }
        }
        if (!create) throw new IllegalStateException("unknown collection");
        update(c, "INSERT INTO jdi_profile_v1 VALUES(?,?,?)", scope, model.identity(), model.dimensions());
        TaskSnapshot.invalidate(c, scope);
    }

    /** Bind an untrusted client to this scope. Only the host can dispatch work. */
    public JdbcJobs authorized(String token) throws SQLException {
        if (session != null) throw new SecurityException("already bound");
        var bound = new JdbcRagKeys(db, model).session(token);
        tx(c -> bound.verify(c, ns, collection));
        return new JdbcJobs(db, root, ns, collection, options, model, bound, maxTokens);
    }

    private JdbcRagKeys.Policy require(Connection c, String source, Action action) throws SQLException {
        if (session == null) return null;
        var policy = session.verify(c, ns, collection);
        if (!policy.permits(source, action)) throw new SecurityException("job access denied");
        return policy;
    }

    <T> T checked(UUID id, Action action, Tx<T> task) throws SQLException {
        return tx(c -> {
            if (session != null) {
                try (var s = sql(c, "SELECT src FROM jdi_job_v1 WHERE scope_id=? AND id=?", scope, id);
                     var rows = s.executeQuery()) {
                    if (!rows.next()) throw new SecurityException("job access denied");
                    require(c, rows.getString(1), action);
                }
            }
            return task.execute(c);
        });
    }

    public UUID submit(String source, String request, Path file) throws IOException, SQLException {
        try (var lease = admit("SUBMIT")) {
            return submit(source, request, file.getFileName().toString(), () -> Files.newInputStream(file));
        }
    }

    UUID submit(String source, String request, String name, dev.docindex.task.TaskStore.Source stream) throws IOException, SQLException {
        key(source);
        key(request);
        if (session != null) tx(c -> require(c, source, Action.JOB_SUBMIT));
        var input = JobArtifacts.capture(snapshots, name, stream);
        var proposed = UUID.randomUUID();
        var committing = new java.util.concurrent.atomic.AtomicBoolean();
        UUID result;
        try {
            result = accept(source, request, input, TaskSettings.pipeline(options).version(), proposed, committing);
        } catch (SQLException | RuntimeException conflict) {
            // After commit begins even a driver error can mean the job was durably accepted.
            if (!committing.get()) {
                try { discard(input); } catch (IOException cleanup) { conflict.addSuppressed(cleanup); }
            }
            throw conflict;
        }
        if (!proposed.equals(result)) discard(input);
        return result;
    }

    private static void discard(InputSnapshot input) throws IOException {
        Files.deleteIfExists(input.path());
        Files.deleteIfExists(input.path().getParent());
    }

    public UUID delete(String source, String request) throws SQLException {
        try (var lease = admit("DELETE")) {
            return deleteAdmitted(source, request);
        }
    }

    UUID deleteAdmitted(String source, String request) throws SQLException {
        return accept(key(source), key(request), null, null, UUID.randomUUID());
    }

    UUID accept(String source, String request, InputSnapshot input, String pipeline, UUID id) throws SQLException {
        return accept(source, request, input, pipeline, id, new java.util.concurrent.atomic.AtomicBoolean());
    }

    private UUID accept(String source, String request, InputSnapshot input, String pipeline, UUID id,
                        java.util.concurrent.atomic.AtomicBoolean committing) throws SQLException {
        String hash = input == null ? null : input.sha256();
        String name = input == null ? null : input.originalFileName();
        String ref = input == null ? null : snapshots.relativize(input.path()).toString().replace('\\', '/');
        for (int attempt = 0; ; attempt++) {
            try {
                return tx(c -> {
                    require(c, source, input == null ? Action.JOB_DELETE : Action.JOB_SUBMIT);
                    profile(c, true);
                    // Bounded database lock stripes coordinate both request tables across processes.
                    int bucket = Objects.hash(scope, request) & 4095;
                    update(c, "MERGE INTO jdi_request_lock_v1 KEY(bucket) VALUES(?)", bucket);
                    try (var s = sql(c, """
                            SELECT j.* FROM jdi_alias_v1 a JOIN jdi_job_v1 j ON j.id=a.job_id
                            WHERE a.scope_id=? AND a.operation=? AND a.request_id=?
                            """, scope, input == null ? "DELETE" : "INGEST", request); var r = s.executeQuery()) {
                        if (r.next()) {
                            if (!source.equals(r.getString("src")) || !Objects.equals(hash, r.getString("input_hash"))
                                    || !Objects.equals(name, r.getString("input_name"))
                                    || !Objects.equals(pipeline, r.getString("pipeline")))
                                throw new IllegalArgumentException("legacy request conflict");
                            return r.getObject("id", UUID.class);
                        }
                    }
                    try (var s = sql(c, "SELECT id,src,input_hash,input_name,pipeline FROM jdi_job_v1 WHERE scope_id=? AND request_id=?",
                            scope, request); var r = s.executeQuery()) {
                        if (r.next()) {
                            if (!source.equals(r.getString(2)) || !Objects.equals(hash, r.getString(3))
                                    || !Objects.equals(name, r.getString(4)) || !Objects.equals(pipeline, r.getString(5)))
                                throw new IllegalArgumentException("request conflict");
                            return r.getObject(1, UUID.class);
                        }
                    }
                    long generation = lockHead(c, source) + 1;
                    if (input != null && generation > 1) {
                        try (var stmt = sql(c, """
                                SELECT j.id,j.stage FROM jdi_job_v1 j JOIN jdi_head_v1 h
                                  ON j.scope_id=h.scope_id AND j.src=h.src AND j.generation=h.generation
                                WHERE j.scope_id=? AND j.src=? AND j.input_hash=? AND j.input_name=? AND j.pipeline=?
                                  AND (j.stage IN ('READY','RUNNING','REVIEW_REQUIRED')
                                      OR (j.stage='PUBLISHED' AND h.active_id=j.id))
                                """, scope, source, hash, name, pipeline); var row = stmt.executeQuery()) {
                            if (row.next()) {
                                UUID existing = row.getObject(1, UUID.class);
                                update(c, "INSERT INTO jdi_alias_v1 VALUES(?,'INGEST',?,?,?)", scope, request, existing,
                                        "PUBLISHED".equals(row.getString(2)) ? "UNCHANGED" : "ACCEPTED");
                                return existing;
                            }
                        }
                    }
                    if (generation == 1) {
                        update(c, "INSERT INTO jdi_head_v1 VALUES(?,?,?,NULL)", scope, source, generation);
                    } else {
                        update(c, "UPDATE jdi_head_v1 SET generation=? WHERE scope_id=? AND src=?", generation, scope, source);
                        update(c, """
                            UPDATE jdi_job_v1 SET stage='SUPERSEDED',claim=NULL WHERE scope_id=? AND src=?
                            AND generation=? AND stage IN ('READY','RUNNING','REVIEW_REQUIRED','FAILED')
                            """, scope, source, generation - 1);
                    }
                    update(c, """
                        INSERT INTO jdi_job_v1(id,scope_id,src,generation,request_id,stage,input_ref,input_name,input_size,input_hash,pipeline)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?)
                        """, id, scope, source, generation, request, input == null ? "DELETED" : "READY",
                            ref, name, input == null ? 0 : input.sizeBytes(), hash, pipeline);
                    if (input == null) {
                        delta(c, source, id);
                        retire(c, source);
                        update(c, "UPDATE jdi_head_v1 SET active_id=NULL WHERE scope_id=? AND src=?", scope, source);
                    }
                    committing.set(true);
                    return id;
                });
            } catch (SQLException e) {
                if (committing.get() || attempt >= 2 || !"23505".equals(e.getSQLState())) throw e;
            }
        }
    }

    long lockHead(Connection c, String source) throws SQLException {
        try (var s = sql(c, "SELECT generation FROM jdi_head_v1 WHERE scope_id=? AND src=? FOR UPDATE", scope, source);
             var r = s.executeQuery()) { return r.next() ? r.getLong(1) : 0; }
    }

    // Count embedding inputs as a multiset, including repeated blocks and moves.
    void delta(Connection c, String source, UUID next) throws SQLException {
        int kept = 0, added = 0, removed = 0;
        try (var s = sql(c, """
                SELECT payload, SUM(CASE WHEN job_id=? THEN 1 ELSE 0 END), COUNT(*)
                FROM jdi_entry_v1 WHERE job_id=? OR job_id=(
                    SELECT active_id FROM jdi_head_v1 WHERE scope_id=? AND src=?)
                GROUP BY payload
                """, next, next, scope, source); var rows = s.executeQuery()) {
            while (rows.next()) {
                int after = rows.getInt(2);
                int before = rows.getInt(3) - after;
                int shared = rows.getString(1) == null ? 0 : Math.min(before, after);
                kept += shared;
                added += after - shared;
                removed += before - shared;
            }
        }
        if (update(c, "UPDATE jdi_job_v1 SET blocks_kept=?,blocks_added=?,blocks_removed=? WHERE id=?",
                kept, added, removed, next) != 1) throw new SQLException("missing revision");
    }

    void retire(Connection c, String source) throws SQLException {
        TaskSnapshot.invalidate(c, scope);
        update(c, """
                UPDATE jdi_job_v1 SET retired_at=CURRENT_TIMESTAMP WHERE id=(
                 SELECT active_id FROM jdi_head_v1 WHERE scope_id=? AND src=?)
                """, scope, source);
    }

    private Task read(Connection c, UUID id) throws SQLException {
        try (var s = sql(c, "SELECT * FROM jdi_job_v1 WHERE scope_id=? AND id=?", scope, id);
             var r = s.executeQuery()) {
            if (!r.next()) throw new NoSuchElementException("unknown job");
            var status = new Status(id, r.getString("src"), r.getLong("generation"), r.getString("stage"),
                    r.getString("artifact"), r.getString("quality"), r.getInt("completed"), r.getInt("total"),
                    r.getString("reviewer"));
            return new Task(status, r.getString("input_ref"), r.getString("input_name"), r.getLong("input_size"),
                    r.getString("input_hash"), r.getString("pipeline"), r.getString("manifest"), r.getObject("claim", UUID.class));
        }
    }

    public Status status(UUID id) throws SQLException {
        try (var lease = admit("STATUS")) {
            return checked(id, Action.JOB_STATUS, c -> read(c, id).status);
        }
    }

    String actor(String supplied) { return session == null ? key(supplied) : session.principal().toString(); }

    public boolean review(UUID id, String quality, String actor, boolean approve) throws SQLException {
        return review(id, quality, actor, approve, null);
    }

    public boolean review(UUID id, String quality, String actor, boolean approve, String reason) throws SQLException {
        try (var lease = admit("REVIEW")) {
            try {
                JdbcCatalog.review(this, id, quality, actor, UUID.randomUUID().toString(), approve, reason);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
    }

    public boolean cancel(UUID id) throws SQLException {
        try (var lease = admit("CANCEL")) {
            return cancelAdmitted(id);
        }
    }

    boolean cancelAdmitted(UUID id) throws SQLException {
        return checked(id, Action.JOB_CANCEL, c -> update(c, """
            UPDATE jdi_job_v1 SET stage='CANCELLED',claim=NULL WHERE scope_id=? AND id=?
            AND stage IN ('READY','RUNNING','REVIEW_REQUIRED','FAILED')
            """, scope, id) == 1);
    }

    public boolean retry(UUID id) throws SQLException {
        try (var lease = admit("RETRY")) {
            try {
                JdbcCatalog.retry(this, id, UUID.randomUUID().toString(), "sdk");
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
    }

    private static final String READY = "(stage='READY' OR (stage='RUNNING' AND lease_end<CURRENT_TIMESTAMP))";
    private static final String LEASE = "CURRENT_TIMESTAMP + INTERVAL '5' MINUTE";

    private Task claim(Connection c, String version) throws SQLException {
        try (var s = sql(c, "SELECT id FROM jdi_job_v1 WHERE scope_id=? AND pipeline=? AND " + READY
                + " ORDER BY created_at,id LIMIT 16", scope, version); var r = s.executeQuery()) {
            while (r.next()) {
                profile(c, false);
                UUID id = r.getObject(1, UUID.class);
                if (update(c, "UPDATE jdi_job_v1 SET stage='RUNNING',claim=?,lease_end=" + LEASE
                        + " WHERE id=? AND " + READY, UUID.randomUUID(), id) == 1) return read(c, id);
            }
            return null;
        }
    }

    private boolean current(Connection c, Task t) throws SQLException {
        return update(c, "UPDATE jdi_job_v1 SET lease_end=" + LEASE +
                " WHERE id=? AND claim=? AND stage='RUNNING' AND lease_end>=CURRENT_TIMESTAMP",
                t.status.id, t.token) == 1;
    }

    /** Run at most one durable dispatch. Poll again after review, retry or lease expiry. */
    public boolean runNext() throws IOException, InterruptedException, SQLException {
        if (session != null) throw new SecurityException("worker only");
        var pipeline = TaskSettings.pipeline(options);
        var t = tx(c -> claim(c, pipeline.version()));
        if (t == null) return false;
        long started = System.nanoTime();
        boolean completed = false;
        try {
            execute(t, pipeline);
            completed = true;
            return true;
        } catch (IOException | SQLException | InterruptedException | RuntimeException e) {
            try {
                tx(c -> update(c, "UPDATE jdi_job_v1 SET stage='FAILED',claim=NULL WHERE id=? AND claim=?",
                        t.status.id, t.token));
            } catch (SQLException failure) { e.addSuppressed(failure); }
            throw e;
        } finally {
            System.getLogger(JdbcJobs.class.getName()).log(System.Logger.Level.DEBUG,
                    "dispatch stage={0} elapsedNanos={1} failed={2}",
                    t.status.artifact == null ? "parse" : "index", System.nanoTime() - started, !completed);
        }
    }

    private void execute(Task t, IndexPipeline pipeline) throws IOException, SQLException, InterruptedException {
        var job = t.status;
        var input = FrozenIndexDocument.snapshot(snapshots, t.ref, t.name, t.size, t.hash);
        String source = tx(c -> {
            try (var s = sql(c, "SELECT source_id FROM jdi_origin_v1 WHERE scope_id=? AND src=? AND last_generation>=?",
                    scope, job.source, job.generation); var r = s.executeQuery()) {
                return r.next() ? r.getString(1) : job.source;
            }
        });
        var identity = new DocumentChunk.Scope(ns, collection, source, job.generation);
        var processor = JobArtifacts.processor(snapshots, root.resolve("attempts"), pipeline);
        if (job.artifact == null) {
            var output = JobArtifacts.parse(processor, input, artifacts, identity, maxTokens, () -> tx(c -> current(c, t)));
            if (output == null) return;
            var frozen = FrozenIndexDocument.read(artifacts, output.getFileName().toString(), identity, t.hash);
            if (frozen.policy() != processor.policy()) throw new IOException("review policy mismatch");
            String state = !frozen.reviewable() ? "REJECTED" : frozen.automatic() ? "READY" : "REVIEW_REQUIRED";
            tx(c -> current(c, t) && update(c, """
                UPDATE jdi_job_v1 SET artifact=?,manifest=?,quality=?,total=?,stage=?,claim=NULL WHERE id=? AND claim=?
                """, frozen.artifactRef(), frozen.manifestHash(), frozen.qualityHash(), frozen.chunks().size(),
                    state, job.id, t.token) == 1);
            return;
        }
        var prepared = JobArtifacts.approved(processor, artifacts, identity, t.hash, job.artifact,
                t.manifest, job.qualityHash, job.total);
        if (!prepared.automatic() && job.reviewer == null) throw new IOException("missing approval");
        int batch = Math.min(model.batchSize(), 16);
        for (int start = job.completed; start < job.total; start += batch) {
            if (!tx(c -> current(c, t))) return;
            int offset = start;
            var chunks = prepared.chunks().subList(start, Math.min(start + batch, job.total));
            var hashes = chunks.stream().map(chunk -> dev.docindex.task.TaskHashes.hash(scope, job.source,
                    model.identity(), Integer.toString(model.dimensions()), chunk.embeddingInput())).toList();
            var cached = tx(c -> {
                var values = new HashMap<String, byte[]>();
                try (var s = sql(c, "SELECT data FROM jdi_payload_v1 WHERE hash=?")) {
                    for (String hash : hashes) {
                        s.setString(1, hash);
                        try (var rows = s.executeQuery()) {
                            if (rows.next()) values.put(hash, rows.getBytes(1));
                        }
                    }
                }
                return values;
            });
            var missing = new LinkedHashMap<String,String>();
            for (int i = 0; i < chunks.size(); i++)
                if (!cached.containsKey(hashes.get(i))) missing.put(hashes.get(i), chunks.get(i).embeddingInput());
            if (!missing.isEmpty()) {
                var projected = JobArtifacts.leased(() -> {
                    try (var timer = dev.docindex.core.parser.StageTimer.EMBED.start()) {
                        return model.embed(List.copyOf(missing.values()));
                    }
                }, () -> tx(c -> current(c, t)));
                if (projected == null) return;
                int position = 0;
                for (String hash : missing.keySet()) {
                    var buffer = ByteBuffer.allocate(model.dimensions() * 4);
                    projected.get(position++).forEach(buffer::putFloat);
                    cached.put(hash, buffer.array());
                }
            }
            var data = new ArrayList<String>();
            var evidence = new ArrayList<String>();
            for (var chunk : chunks) {
                data.add(JSON.writeValueAsString(chunk));
                evidence.add(JobArtifacts.provenance(chunk, prepared, t.hash, null,
                        !missing.containsKey(hashes.get(data.size() - 1)), maxTokens));
            }
            if (!tx(c -> {
                if (!current(c, t)) return false;
                for (int i = 0; i < chunks.size(); i++) {
                    var hash = hashes.get(i);
                    update(c, """
                            INSERT INTO jdi_payload_v1(hash,data)
                            SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM jdi_payload_v1 WHERE hash=?)
                            """, hash, cached.get(hash), hash);
                    update(c, """
                            INSERT INTO jdi_entry_v1(job_id,seq,chunk_json,embedding,provenance,payload)
                            VALUES(?,?,?,?,?,?)
                            """, job.id, offset + i, data.get(i), new byte[0], evidence.get(i), hash);
                }
                if (update(c, "UPDATE jdi_job_v1 SET completed=? WHERE id=? AND completed=? AND claim=?",
                        offset + chunks.size(), job.id, offset, t.token) != 1) throw new SQLException("lost cursor");
                return true;
            })) return;
        }
        JobArtifacts.approved(processor, artifacts, identity, t.hash, job.artifact, t.manifest, job.qualityHash, job.total);
        FrozenIndexDocument.snapshot(snapshots, t.ref, t.name, t.size, t.hash);
        try (var timer = dev.docindex.core.parser.StageTimer.PUBLISH.start()) {
            tx(c -> {
                if (lockHead(c, job.source) != job.generation || !current(c, t)) return false;
                if (update(c, """
                    UPDATE jdi_job_v1 SET stage='PUBLISHED',claim=NULL WHERE id=? AND claim=? AND completed=total
                    AND total=(SELECT COUNT(*) FROM jdi_entry_v1 WHERE job_id=?)
                    """, job.id, t.token, job.id) != 1) throw new SQLException("incomplete generation");
                delta(c, job.source, job.id);
                retire(c, job.source);
                return update(c, "UPDATE jdi_head_v1 SET active_id=? WHERE scope_id=? AND src=?", job.id, scope, job.source) == 1;
            });
        }
    }

    record Evidence(Hit hit, long generation, String provenance) {}

    public List<Hit> search(String query, int limit) throws IOException, SQLException, InterruptedException {
        try (var lease = admit("SEARCH")) {
            return evidence(query, limit).stream().map(Evidence::hit).toList();
        }
    }

    List<Evidence> evidence(String query, int limit) throws IOException, SQLException, InterruptedException {
        return evidence(query, limit, null);
    }

    List<Evidence> evidence(String query, int limit, Projection projection)
            throws IOException, SQLException, InterruptedException {
        if (limit < 1 || limit > 1000 || query.isBlank() || query.length() > 8192) throw new IllegalArgumentException();
        tx(c -> { require(c, "", Action.JOB_QUERY); profile(c, false); return true; });
        var vector = model.embed(List.of(query)).getFirst();
        var order = Comparator.comparingDouble((Evidence e) -> e.hit.cosine).reversed()
                .thenComparing(e -> e.hit.source).thenComparingInt(e -> e.hit.chunk.ordinal());
        var best = new PriorityQueue<>(order.reversed());
        UUID expected = null;
        List<ChunkKey> candidates = List.of();
        if (projection != null) {
            if (!scope.equals(projection.scopeId())) throw new IllegalArgumentException("projection scope mismatch");
            try {
                if (projection instanceof JdbcRagIndex.Refreshable live) live.refreshForQuery();
                expected = projection.generation();
                if (expected != null) candidates = List.copyOf(projection.nearest(vector, 2 * limit));
                if (!Objects.equals(expected, projection.generation())) expected = null;
            } catch (IOException | SQLException failure) {
                expected = null;
                System.getLogger(JdbcJobs.class.getName()).log(System.Logger.Level.WARNING,
                        "Projection unavailable, using exact task search ({0})", failure.getClass().getSimpleName());
            }
        }
        try (var c = db.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            c.setAutoCommit(false);
            var policy = require(c, "", Action.JOB_QUERY);
            if (expected != null && expected.equals(TaskSnapshot.generation(c, scope))) {
                var probe = ScanVector.of(vector);
                try (var s = sql(c, EVIDENCE + " AND h.src=? AND e.seq=?", scope)) {
                    for (var key : new LinkedHashSet<>(candidates)) {
                        s.setString(2, key.sourceId());
                        s.setInt(3, key.ordinal());
                        try (var rows = s.executeQuery()) { rank(rows, probe, policy, best, limit); }
                    }
                }
            }
            if (best.size() < limit) {
                best.clear();
                exact(c, vector, policy, best, limit);
            }
            c.commit();
        }
        return best.stream().sorted(order).toList();
    }

    List<TaskSearch.Result> advanced(String query, TaskSearch.Options options, dev.docindex.rag.Retrieval.Reranker reranker)
            throws SQLException, IOException, InterruptedException {
        return advanced(query, options, reranker, null, null);
    }

    List<TaskSearch.Result> advanced(String query, TaskSearch.Options options,
                                     dev.docindex.rag.Retrieval.Reranker reranker, TaskSearch.Manifest manifest,
                                     TaskSearch.QueryEncoding encoding)
            throws SQLException, IOException, InterruptedException {
        var queries = AdvancedScan.queries(query, options);
        Selection select = manifest == null
                ? (c, policy) -> AdvancedScan.scope(c, scope, options.filter(), policy)
                : required(manifest);
        var scopeBefore = authorizedScope(select);
        if (scopeBefore.isEmpty()) return List.of();
        var encoder = encoding == null || options.vector() == 0 ? model
                : encoding.forQuery(model, scope, session == null ? "host" : session.principal().toString(),
                        manifest.profileHash(), query);
        var scan = new AdvancedScan(queries, options, encoder, scopeBefore);
        TaskSearch.Snapshot snapshot;
        try (var c = db.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            c.setAutoCommit(false);
            var policy = require(c, "", Action.JOB_QUERY);
            profile(c, false);
            var current = select.read(c, policy);
            if (!current.equals(scopeBefore)) throw changed(manifest);
            snapshot = scan.select(c, current, policy);
            c.commit();
        }
        if (reranker != null && !authorizedScope(select).equals(scopeBefore)) throw changed(manifest);
        var result = manifest == null ? scan.rank(snapshot, reranker) : scan.byIdentity(snapshot);
        if (!authorizedScope(select).equals(scopeBefore)) throw changed(manifest);
        return result;
    }

    private static IOException changed(TaskSearch.Manifest manifest) {
        return manifest == null ? new IOException("Active task selection changed") : new TaskSearch.SnapshotMismatch();
    }

    @FunctionalInterface
    private interface Selection {
        List<AdvancedScan.Revision> read(Connection connection, JdbcRagKeys.Policy policy) throws SQLException, IOException;
    }

    void recheck(TaskSearch.Manifest manifest) throws SQLException, IOException {
        authorizedScope(required(manifest));
    }

    private Selection required(TaskSearch.Manifest manifest) throws IOException {
        String pipeline = TaskSettings.pipeline(options).version();
        return (c, policy) -> AdvancedScan.verified(c, scope, manifest, policy, pipeline);
    }

    private List<AdvancedScan.Revision> authorizedScope(Selection select) throws SQLException, IOException {
        try (var c = db.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            c.setAutoCommit(false);
            var policy = require(c, "", Action.JOB_QUERY);
            profile(c, false);
            var revisions = select.read(c, policy);
            c.commit();
            return revisions;
        }
    }

    private static final String EVIDENCE = """
            SELECT h.src,e.job_id,e.chunk_json,CASE WHEN e.payload IS NULL THEN e.embedding ELSE (SELECT data FROM jdi_payload_v1 WHERE hash=e.payload) END,j.generation,e.provenance,j.artifact,j.input_hash
            FROM jdi_head_v1 h JOIN jdi_job_v1 j ON j.id=h.active_id
            JOIN jdi_entry_v1 e ON e.job_id=h.active_id WHERE h.scope_id=?
            """;

    // One immutable snapshot per catalog. Never share principals, evidence or grants.
    private record VectorRow(String source, int ordinal, ScanVector vector) {}
    private record Scan(String scope, UUID generation, List<VectorRow> rows) {}

    static final class ScanCache {
        private volatile Scan current;
        private final java.util.concurrent.atomic.AtomicBoolean loading = new java.util.concurrent.atomic.AtomicBoolean();
    }

    @FunctionalInterface
    private interface Visitor {
        void accept(String source, int ordinal, ScanVector vector) throws IOException;
    }

    private void scan(Connection c, Visitor visitor) throws IOException, SQLException {
        var version = TaskSnapshot.generation(c, scope);
        var cached = scans.current;
        if (cached != null && cached.scope.equals(scope) && cached.generation.equals(version)) {
            for (var row : cached.rows) visitor.accept(row.source, row.ordinal, row.vector);
            return;
        }
        long remaining = Math.clamp(Long.getLong("docindex.task.scan.mib", 64L), 0L, 512L) << 20;
        // Concurrent misses stream without waiting or allocating a second snapshot.
        boolean owner = remaining > 0 && version != null && scans.loading.compareAndSet(false, true);
        try (var s = sql(c, """
                SELECT h.src,e.seq,COALESCE(v.data,e.embedding)
                FROM jdi_head_v1 h JOIN jdi_entry_v1 e ON e.job_id=h.active_id
                LEFT JOIN jdi_payload_v1 v ON v.hash=e.payload WHERE h.scope_id=?
                """, scope)) {
            ArrayList<VectorRow> rows = owner ? new ArrayList<>() : null;
            s.setFetchSize(128);
            try (var result = s.executeQuery()) {
                while (result.next()) {
                    var source = result.getString(1);
                    int ordinal = result.getInt(2);
                    var bytes = ScanVector.decode(result.getBytes(3));
                    visitor.accept(source, ordinal, bytes);
                    if (rows != null) {
                        remaining -= 128L + 2L * source.length() + bytes.bytes();
                        if (remaining < 0) rows = null;
                        else rows.add(new VectorRow(source, ordinal, bytes));
                    }
                }
            }
            if (owner) scans.current = rows == null ? null : new Scan(scope, version, List.copyOf(rows));
        } finally {
            if (owner) scans.loading.set(false);
        }
    }

    // Keep the large JSON fields out of the database's materialized scan. Both reads
    // use the caller's serializable snapshot. seq is the frozen chunk ordinal.
    private void exact(Connection c, List<Float> vector, JdbcRagKeys.Policy policy,
                       PriorityQueue<Evidence> best, int limit) throws SQLException, IOException {
        record Candidate(String source, int ordinal, double score) {}
        var probe = ScanVector.of(vector);
        var order = Comparator.comparingDouble(Candidate::score).reversed()
                .thenComparing(Candidate::source).thenComparingInt(Candidate::ordinal);
        var selected = new PriorityQueue<>(order.reversed());
        scan(c, (source, ordinal, bytes) -> {
            if (policy != null && !policy.permits(source, Action.JOB_SEARCH)) return;
            double score = probe.similarity(bytes);
            if (selected.size() == limit && score < selected.element().score()) return;
            selected.add(new Candidate(source, ordinal, score));
            if (selected.size() > limit) selected.remove();
        });
        try (var s = sql(c, EVIDENCE + " AND h.src=? AND e.seq=?", scope)) {
            for (var candidate : selected) {
                s.setString(2, candidate.source());
                s.setInt(3, candidate.ordinal());
                try (var rows = s.executeQuery()) {
                    if (!rows.next()) throw new IOException("missing selected task evidence");
                    best.add(evidenceRow(rows, candidate.score()));
                }
            }
        }
    }

    private void rank(ResultSet r, ScanVector probe, JdbcRagKeys.Policy policy,
                      PriorityQueue<Evidence> best, int limit) throws IOException, SQLException {
        while (r.next()) {
            if (policy != null && !policy.permits(r.getString(1), Action.JOB_SEARCH)) continue;
            double score = probe.similarity(ScanVector.decode(r.getBytes(4)));
            if (best.size() >= limit && score < best.element().hit.cosine) continue;
            best.add(evidenceRow(r, score));
            if (best.size() > limit) best.remove();
        }
    }

    private Evidence evidenceRow(ResultSet r, double score) throws SQLException, IOException {
        var chunk = JSON.readValue(r.getString(3), DocumentChunk.class);
        String metadata = r.getString(6);
        if (metadata == null) {
            // Older embedded rows did not persist parser warnings or inference counts.
            metadata = JSON.writeValueAsString(Map.of("sourceRanges", chunk.sourceRanges(),
                    "headingPath", chunk.headingPath(), "artifactRef", r.getString(7),
                    "inputSha256", r.getString(8), "precision", "MARKDOWN_UTF16"));
        }
        return new Evidence(new Hit(r.getString(1), r.getObject(2, UUID.class), chunk, score),
                r.getLong(5), metadata);
    }
}
