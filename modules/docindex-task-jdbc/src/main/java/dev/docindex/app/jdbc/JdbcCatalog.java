package dev.docindex.app.jdbc;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.task.TaskHashes;
import dev.docindex.task.TaskStore;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;

import static dev.docindex.app.jdbc.JdbcJobs.*;
import static dev.docindex.app.internal.MigrationSql.*;
import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;

/** Maps the original SDK contracts to the portable transactional queue. */
public final class JdbcCatalog implements TaskBackend.Projected, TaskBackend.Advanced {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DataSource db;
    private final JdbcJobs.ScanCache scans = new JdbcJobs.ScanCache();
    private final TaskSettings config;
    private final JobEmbeddings binding;
    private final java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
    private JdbcRagKeys.Session session;

    private boolean accepts(CollectionProfile p) {
        if (p.usesProvider(binding.provider())) return true;
        // The SDK can inject the same local encoder used by the CLI. portable() checks its digest.
        return p.modelId().equals("char-bigram-v1") && p.dimensions() == 512 &&
                (binding.provider().equals("custom") && p.usesProvider("local")
                || binding.provider().equals("local") && p.usesProvider("custom"));
    }

    private void writable() {
        if (binding.readOnly()) throw new SecurityException("collection is read-only");
    }

    private void host() {
        if (session != null) throw new SecurityException("host only");
    }

    @Override public TaskBackend.Scan scan(java.nio.file.Path root, String name, boolean prune)
            throws SQLException, IOException {
        host();
        writable();
        var profile = profile(name);
        var jobs = jobs(profile, null);
        return ScanFiles.run(root, config.directory().resolve("snapshots"), JobArtifacts.maxInputBytes(),
                TaskSettings.pipeline(config.options()).version(),
                (managed, path, rule) -> new JdbcScan(jobs, profile, managed, path, rule, prune));
    }

    @Override public TaskBackend.Gc gc(String name, int days, boolean apply) throws SQLException, IOException {
        host();
        writable();
        if (days < 0) throw new IllegalArgumentException("invalid retention");
        return JdbcScan.gc(collection(name), config.directory(), days, apply);
    }

    @Override public JdbcRagKeys keys(String name) throws SQLException {
        host();
        var p = lookup(name, null);
        if (!accepts(p)) throw new IllegalArgumentException("provider mismatch");
        return new JdbcRagKeys(db, binding.portable(new JobEmbeddings.Profile(p.modelId(), p.modelDigest(), p.dimensions())));
    }

    void restrict(JdbcRagKeys.Session credential) { session = credential; }

    public JdbcCatalog(DataSource db, TaskSettings config, JobEmbeddings binding) {
        // create() probes the binding before constructing JdbcJobs. Reject it before any paid probe.
        if (IndexPipeline.structuredText() && !"local".equals(binding.provider())) {
            throw new IllegalArgumentException("Structured evidence requires local embeddings");
        }
        this.db = db;
        this.config = config;
        this.binding = binding;
    }

    public JdbcJobs jobs(CollectionProfile p, JdbcRagKeys.Session session) {
        if (!p.namespace().equals(config.namespace()) || !accepts(p))
            throw new IllegalArgumentException("collection profile mismatch");
        var profile = new JobEmbeddings.Profile(p.modelId(), p.modelDigest(), p.dimensions());
        return new JdbcJobs(db, config.directory(), p.namespace(), p.name(), config.options(),
                binding.portable(profile), session, p.maxInputTokens(), scans);
    }

    public CollectionProfile create(String name) throws SQLException, IOException, InterruptedException {
        if (session != null) throw new SecurityException("host only");
        if ("openai".equals(binding.provider())) {
            var existing = find(name, null);
            if (existing != null) return validated(name, existing);
        }
        var model = binding.probe(config.model());
        var max = binding.contextLength(model);
        var hash = TaskHashes.profileHash(binding.provider(), model.modelId(), model.digest(), model.dimensions(), max);
        var p = new CollectionProfile(UUID.randomUUID(), config.namespace(), name, model.modelId(),
                model.digest(), model.dimensions(), hash, max);
        var jobs = jobs(p, null);
        String json = JSON.writeValueAsString(p);
        try {
            jobs.tx(c -> {
                jobs.profile(c, true);
                return update(c, "INSERT INTO jdi_catalog_v1 VALUES (?,?,?,?)", jobs.scope, config.namespace(), name, json);
            });
        } catch (SQLException conflict) {
            if (!"23505".equals(conflict.getSQLState())) throw conflict;
        }
        var stored = lookup(name, null);
        if (!stored.profileHash().equals(hash)) {
            if (!accepts(stored) || !stored.modelDigest().equals(model.digest())
                    || !stored.modelId().equals(model.modelId()) || stored.dimensions() != model.dimensions())
                throw new IllegalArgumentException("collection profile conflict");
        }
        return stored;
    }

    /** Verify stored H2 metadata and the configured immutable binding without a remote probe. */
    public CollectionProfile reopen(String name) throws SQLException {
        host();
        return validated(name, lookup(name, null));
    }

    private CollectionProfile validated(String name, CollectionProfile stored) throws SQLException {
        String provider = binding.provider();
        boolean local = "local".equals(provider) && "char-bigram-v1".equals(stored.modelId()) && stored.dimensions() == 512;
        if (!(local || "openai".equals(provider)) || !name.equals(stored.name())
                || !config.model().equals(stored.modelId()) || stored.id() == null || stored.profileHash() == null
                || !stored.usesProvider(provider) || stored.maxInputTokens() != null) {
            throw new IllegalArgumentException("collection profile conflict");
        }
        var jobs = jobs(stored, null);
        try (var c = db.getConnection()) {
            jobs.profile(c, false);
        }
        return stored;
    }

    private CollectionProfile lookup(String name, UUID id) throws SQLException {
        var profile = find(name, id);
        if (profile == null) throw new IllegalArgumentException("unknown job or collection");
        return profile;
    }

    private CollectionProfile find(String name, UUID id) throws SQLException {
        var query = id == null ? "SELECT profile FROM jdi_catalog_v1 WHERE ns=? AND collection_name=?"
                : "SELECT profile FROM jdi_catalog_v1 c JOIN jdi_job_v1 j ON c.scope_id=j.scope_id WHERE ns=? AND j.id=?";
        try (var c = db.getConnection(); var s = sql(c, query, config.namespace(), id == null ? name : id);
             var r = s.executeQuery()) {
            if (!r.next()) return null;
            return JSON.readValue(r.getString(1), CollectionProfile.class);
        } catch (IOException e) { throw new SQLException("invalid collection profile", e); }
    }

    CollectionProfile profile(String name) throws SQLException { return lookup(name, null); }

    JdbcJobs collection(String name) throws SQLException { return jobs(lookup(name, null), session); }
    @Override public String collectionOf(UUID id) throws SQLException {
        host();
        return lookup(null, id).name();
    }

    JdbcJobs job(UUID id) throws SQLException { return jobs(lookup(null, id), session); }

    public boolean dispatch() throws SQLException, IOException, InterruptedException {
        host();
        writable();
        var names = new ArrayList<String>();
        try (var c = db.getConnection(); var s = sql(c, """
                SELECT collection_name FROM jdi_catalog_v1 c WHERE ns=? AND EXISTS (
                  SELECT 1 FROM jdi_job_v1 j WHERE c.scope_id=j.scope_id AND
                    (stage='READY' OR (stage='RUNNING' AND lease_end<CURRENT_TIMESTAMP)))
                ORDER BY collection_name
                """, config.namespace()); var rows = s.executeQuery()) {
            while (rows.next()) names.add(rows.getString(1));
        }
        if (names.isEmpty()) return false;
        return collection(names.get(Math.floorMod(next.getAndIncrement(), names.size()))).runNext();
    }

    static UUID sourceId(JdbcJobs jobs, String key) throws SQLException {
        return jobs.tx(c -> sourceId(c, jobs, key));
    }

    private static UUID sourceId(Connection c, JdbcJobs jobs, String key) throws SQLException {
        try (var s = sql(c, "SELECT source_id FROM jdi_origin_v1 WHERE scope_id=? AND src=?", jobs.scope, key);
             var r = s.executeQuery()) {
            if (r.next()) return r.getObject(1, UUID.class);
        }
        return UUID.nameUUIDFromBytes((jobs.scope + ":" + key).getBytes(StandardCharsets.UTF_8));
    }

    static boolean unchanged(JdbcJobs jobs, String request) throws SQLException {
        return jobs.tx(c -> {
            try (var s = sql(c, "SELECT result FROM jdi_alias_v1 WHERE scope_id=? AND operation='INGEST' AND request_id=?",
                    jobs.scope, request); var r = s.executeQuery()) {
                return r.next() && "UNCHANGED".equals(r.getString(1));
            }
        });
    }

    static long generation(JdbcJobs jobs, UUID id) throws SQLException {
        return jobs.tx(c -> {
            try (var s = sql(c, "SELECT generation FROM jdi_job_v1 WHERE scope_id=? AND id=?", jobs.scope, id);
                 var r = s.executeQuery()) {
                if (!r.next()) throw new SQLException("unknown generation");
                return r.getLong(1);
            }
        });
    }

    public JobInfo info(UUID id) throws SQLException {
        var jobs = job(id);
        return jobs.checked(id, JOB_STATUS, c -> {
            try (var s = sql(c, """
                    SELECT j.*,h.active_id,(SELECT COUNT(*) FROM jdi_action_v1 a WHERE a.job_id=j.id) actions,
                    (SELECT COUNT(*) FROM jdi_action_v1 a WHERE a.job_id=j.id AND kind='RETRY') retries
                    FROM jdi_job_v1 j JOIN jdi_head_v1 h ON j.scope_id=h.scope_id AND j.src=h.src
                    WHERE j.scope_id=? AND j.id=?
                    """, jobs.scope, id); var r = s.executeQuery()) {
                if (!r.next()) throw new IllegalArgumentException("unknown job");
                String state = r.getString("stage");
                String status = switch (state) {
                    case "READY" -> "ACCEPTED";
                    case "REJECTED" -> "FAILED";
                    case "PURGING", "PURGED", "DELETED" -> "SUPERSEDED";
                    default -> state;
                };
                String key = r.getString("src");
                return new JobInfo(id, sourceId(c, jobs, key), key, jobs.collection, r.getLong("generation"),
                        1 + r.getLong("actions"), status, status.equals("FAILED") ? state : null,
                        switch (state) {
                            case "READY" -> "PENDING";
                            case "RUNNING" -> "DELIVERED";
                            default -> "CLOSED";
                        }, id.equals(r.getObject("active_id", UUID.class)), 0, null, r.getString("artifact"),
                        r.getString("quality"), r.getInt("completed"), r.getInt("total"), state,
                        switch (state) {
                            case "READY" -> "WAITING";
                            case "RUNNING" -> "PICKED";
                            default -> "ABSENT";
                        }, r.getInt("retries"));
            }
        });
    }

    private static void lock(Connection c, UUID id) throws SQLException {
        try (var s = sql(c, "SELECT id FROM jdi_job_v1 WHERE id=? FOR UPDATE", id); var r = s.executeQuery()) {
            if (!r.next()) throw new IllegalArgumentException("unknown job");
        }
    }

    private static Review decision(Connection c, UUID id) throws SQLException {
        try (var s = sql(c, """
                SELECT * FROM jdi_action_v1 a JOIN jdi_job_v1 j ON a.job_id=j.id
                WHERE job_id=? AND kind IN ('APPROVE','REJECT')
                """, id); var r = s.executeQuery()) {
            if (!r.next()) return null;
            var decision = Decision.valueOf(r.getString("kind"));
            return new Review(id, r.getLong("generation"), r.getString("report"), decision, r.getString("actor"),
                    r.getString("request_id"), r.getString("reason"), decision == Decision.APPROVE ? r.getLong("seq") : null,
                    r.getString(8));
        }
    }

    @Override public Optional<Review> decision(UUID id) throws SQLException {
        return job(id).checked(id, JOB_REVIEW, c -> Optional.ofNullable(decision(c, id)));
    }

    public Review review(UUID id, String hash, String actor, String request, boolean approve, String reason) throws SQLException {
        writable();
        return review(job(id), id, hash, actor, request, approve, reason);
    }

    static Review review(JdbcJobs jobs, UUID id, String hash, String actor, String request, boolean approve, String reason) throws SQLException {
        return jobs.checked(id, JOB_REVIEW, c -> {
            lock(c, id);
            if (!approve && reason == null || reason != null &&
                    (reason.isBlank() || reason.length() > 1024 || reason.indexOf(0) >= 0))
                throw new IllegalArgumentException("invalid review reason");
            var old = decision(c, id);
            Objects.requireNonNull(request, "request");
            String principal = jobs.actor(actor);
            var decision = approve ? Decision.APPROVE : Decision.REJECT;
            if (old != null) {
                if (old.requestKey().equals(request) && old.actor().equals(principal) && old.decision() == decision
                        && old.qualityReportSha256().equals(hash) && Objects.equals(old.reason(), reason)) return old;
                throw new IllegalArgumentException("review conflict");
            }
            if (request.isBlank() || update(c, """
                    UPDATE jdi_job_v1 SET reviewer=?,stage=? WHERE id=? AND quality=? AND stage='REVIEW_REQUIRED'
                    """, principal, approve ? "READY" : "REJECTED", id, hash) != 1)
                throw new IllegalArgumentException("invalid review");
            recordAction(c, id, decision.name(), request, principal, hash, reason);
            return decision(c, id);
        });
    }

    private static long recordAction(Connection c, UUID id, String kind, String request, String actor,
                                     String hash, String reason) throws SQLException {
        long seq;
        try (var s = sql(c, "SELECT COUNT(*) FROM jdi_action_v1 WHERE job_id=?", id); var r = s.executeQuery()) {
            r.next();
            seq = r.getLong(1) + 2;
        }
        update(c, """
                INSERT INTO jdi_action_v1(job_id,kind,request_id,actor,report,reason,seq) VALUES(?,?,?,?,?,?,?)
                """, id, kind, request, actor, hash, reason, seq);
        return seq;
    }

    public Recovery retry(UUID id, String request, String actor) throws SQLException {
        writable();
        return retry(job(id), id, request, actor);
    }

    static Recovery retry(JdbcJobs jobs, UUID id, String request, String actor) throws SQLException {
        return jobs.checked(id, JOB_RETRY, c -> {
            lock(c, id);
            String principal = jobs.actor(actor);
            int count = 0;
            try (var s = sql(c, "SELECT * FROM jdi_action_v1 WHERE job_id=? AND kind='RETRY' ORDER BY seq", id);
                 var r = s.executeQuery()) {
                while (r.next()) {
                    count++;
                    if (request.equals(r.getString("request_id"))) {
                        if (!principal.equals(r.getString("actor"))) throw new IllegalArgumentException("retry conflict");
                        return new Recovery(id, r.getLong("seq"), "FAILED", 3 - count);
                    }
                }
            }
            if (request.isBlank() || count >= 3 || update(c,
                    "UPDATE jdi_job_v1 SET stage='READY' WHERE id=? AND stage='FAILED'", id) != 1)
                throw new IllegalArgumentException("invalid retry");
            return new Recovery(id, recordAction(c, id, "RETRY", request, principal, null, "FAILED"), "FAILED", 2 - count);
        });
    }

    public List<TaskSearch.Result> advanced(String name, String query, TaskSearch.Options options,
            dev.docindex.rag.Retrieval.Reranker reranker) throws SQLException, IOException, InterruptedException {
        return collection(name).advanced(query, options, reranker);
    }

    public void recheck(String name, TaskSearch.Manifest manifest) throws SQLException, IOException {
        if (manifest == null) throw new IllegalArgumentException("missing manifest");
        collection(name).recheck(manifest);
    }

    public List<TaskSearch.Result> strict(String name, String query, TaskSearch.Manifest manifest, int limit,
                                          int vector, TaskSearch.QueryEncoding encoding)
            throws SQLException, IOException, InterruptedException {
        if (manifest == null || limit < 1 || limit > 24 || vector < 0 || vector > 1) {
            throw new IllegalArgumentException("strict search bounds");
        }
        var stored = lookup(name, null);
        if (!manifest.profileHash().equals(stored.profileHash())) throw new TaskSearch.SnapshotMismatch();
        if (vector != 0 && !"local".equals(binding.provider())) throw new SecurityException("local vectors required");
        var plan = new dev.docindex.rag.SearchPlan(limit, 50, 1, false, 1, 0);
        var options = new TaskSearch.Options(plan, 1, vector, List.of());
        return jobs(stored, session).advanced(query, options, null, manifest, encoding);
    }

    public List<SearchHit> search(String name, String query, int limit) throws SQLException, IOException, InterruptedException {
        return search(name, query, limit, null);
    }

    public List<SearchHit> search(String name, String query, int limit,
                                   JdbcRagIndex.Projection projection)
            throws SQLException, IOException, InterruptedException {
        if (limit > 100) throw new IllegalArgumentException("invalid limit");
        var jobs = collection(name);
        var results = new ArrayList<SearchHit>();
        for (var row : jobs.evidence(query, limit, projection)) {
            var hit = row.hit();
            var chunk = hit.chunk();
            results.add(new SearchHit(chunk.id(), hit.source(), row.generation(), chunk.ordinal(),
                    chunk.text(), row.provenance(), 1 - hit.cosine()));
        }
        return List.copyOf(results);
    }

    @Override public String cancel(UUID id) throws SQLException {
        writable();
        return job(id).cancelAdmitted(id) ? "CANCELLED" : "UNCHANGED";
    }

    @Override public IngestResult submit(String collection, String key, String request, String name, Source source)
            throws IOException, SQLException {
        writable();
        var jobs = collection(collection);
        var id = jobs.submit(key, request, name, source);
        boolean same = unchanged(jobs, request);
        return new IngestResult(same ? "UNCHANGED" : "ACCEPTED", sourceId(jobs, key),
                generation(jobs, id), same ? null : id);
    }

    @Override public Deletion delete(String collection, String key, String request) throws SQLException {
        writable();
        var jobs = collection(collection);
        var id = jobs.deleteAdmitted(key, request);
        return new Deletion("DELETED", sourceId(jobs, key), generation(jobs, id));
    }
}
