package dev.docindex.app.jdbc;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.api.EmbeddingText;
import dev.docindex.rag.*;
import dev.docindex.rag.jdbc.JdbcRagIndex.Action;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.jdbc.internal.ScanVector;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

import static dev.docindex.app.internal.MigrationSql.sql;

/** H2 may materialize a whole ResultSet regardless of fetch size. Keep large fields out of unbounded queries. */
final class AdvancedScan {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int PAGE = 32;
    private static final long POSTING_BYTES = 32L << 20;
    private static final Comparator<VectorStore.Match> ORDER =
            Comparator.comparingDouble(VectorStore.Match::similarity).reversed().thenComparing(VectorStore.Match::id);

    record Revision(String source, UUID job, long generation, int count) {}
    private record Location(Revision revision, int ordinal) {}
    private record Probe(ScanVector vector, PriorityQueue<VectorStore.Match> window) {}
    private final List<String> queries;
    private final TaskSearch.Options options;
    private final List<Probe> probes;
    private final int vectorBytes;
    private final long evidenceBudget;
    private final Bm25.QueryIndex lexical;
    private final Map<UUID, Location> locations = new HashMap<>();
    private final List<Retrieval.Lane> lanes = new ArrayList<>();

    // H2 heads may already name a newer, still unapproved generation. Only the active job supplies a revision.
    static List<Revision> scope(Connection c, String scope, TaskSearch.Filter filter, JdbcRagKeys.Policy policy)
            throws SQLException, IOException {
        return scope(c, scope, filter, policy, null);
    }

    static List<Revision> verified(Connection c, String scope, TaskSearch.Manifest manifest,
                                   JdbcRagKeys.Policy policy, String pipeline) throws SQLException, IOException {
        var keys = List.copyOf(manifest.generations().keySet());
        if (policy != null && keys.stream().anyMatch(key -> !policy.permits(key, Action.JOB_SEARCH))) {
            throw new SecurityException("source denied");
        }
        try (var s = sql(c, "SELECT profile FROM jdi_catalog_v1 WHERE scope_id=?", scope);
             var rows = s.executeQuery()) {
            if (!rows.next()) throw new TaskSearch.SnapshotMismatch();
            var profile = JSON.readValue(rows.getString(1), dev.docindex.task.TaskStore.CollectionProfile.class);
            if (!manifest.profileHash().equals(profile.profileHash())
                    || !scope.equals(TaskSnapshot.scope(profile.namespace(), profile.name()))) {
                throw new TaskSearch.SnapshotMismatch();
            }
        }
        var checked = new ArrayList<Revision>(keys.size());
        long count = 0;
        for (int from = 0; from < keys.size(); from += 100) {
            var batch = keys.subList(from, Math.min(from + 100, keys.size()));
            var filter = new TaskSearch.Filter(batch, 1, Long.MAX_VALUE);
            var found = scope(c, scope, filter, policy, pipeline);
            if (found.size() != batch.size()) throw new TaskSearch.SnapshotMismatch();
            for (var revision : found) {
                if (!Objects.equals(manifest.generations().get(revision.source()), revision.generation())) {
                    throw new TaskSearch.SnapshotMismatch();
                }
                if ((count += revision.count()) > TaskSearch.Snapshot.MAX_CHUNKS) {
                    throw new IOException("Search snapshot too large");
                }
                checked.add(revision);
            }
        }
        return List.copyOf(checked);
    }

    private static List<Revision> scope(Connection c, String scope, TaskSearch.Filter filter, JdbcRagKeys.Policy policy,
                                        String pipeline) throws SQLException, IOException {
        var revisions = new ArrayList<Revision>();
        long total = 0;
        String cursor = "";
        try (var s = sql(c, """
                SELECT h.src,j.id,j.generation,j.total,j.completed,j.pipeline,j.stage FROM jdi_head_v1 h
                JOIN jdi_job_v1 j ON j.id=h.active_id AND j.src=h.src AND j.scope_id=h.scope_id
                WHERE h.scope_id=? AND h.src>?
                """ + filter.condition(false) + " ORDER BY h.src LIMIT 256", scope)) {
            filter.bind(s, 3);
            while (true) {
                s.setString(2, cursor);
                int n = 0;
                try (var rows = s.executeQuery()) {
                    while (rows.next()) {
                        cursor = rows.getString(1);
                        n++;
                        if (policy != null && !policy.permits(cursor, Action.JOB_SEARCH)) continue;
                        if (pipeline != null && (!pipeline.equals(rows.getString(6)) || !"PUBLISHED".equals(rows.getString(7)))) {
                            throw new TaskSearch.SnapshotMismatch();
                        }
                        int size = rows.getInt(4);
                        if (size <= 0 || rows.getInt(5) != size) throw new IOException("Incomplete active task");
                        if ((total += size) > TaskSearch.Snapshot.MAX_CHUNKS) throw new IOException("Search snapshot too large");
                        revisions.add(new Revision(cursor, rows.getObject(2, UUID.class), rows.getLong(3), size));
                    }
                }
                if (n < 256) return revisions;
            }
        }
    }

    static List<String> queries(String query, TaskSearch.Options options) {
        var unique = new LinkedHashSet<>(List.of(query));
        unique.addAll(options.expansions());
        if (unique.stream().anyMatch(q -> q.isBlank() || q.length() > 8192)) throw new IllegalArgumentException("query bounds");
        return List.copyOf(unique);
    }

    AdvancedScan(List<String> queries, TaskSearch.Options options, EmbeddingModel model, List<Revision> revisions)
            throws IOException, InterruptedException {
        // Leave room for a page, score maps, compact query postings and the source manifests.
        long count = revisions.stream().mapToLong(Revision::count).sum();
        evidenceBudget = TaskSearch.Snapshot.MAX_BYTES - (32L << 20) - (options.lexical() == 0 ? 0 : POSTING_BYTES)
                - count * 192L - revisions.size() * 768L;
        if (evidenceBudget < 0) throw new IOException("Search snapshot too large");
        this.queries = queries;
        vectorBytes = Math.multiplyExact(model.dimensions(), Float.BYTES);
        this.options = options;
        lexical = options.lexical() == 0 ? null : new Bm25.QueryIndex(queries, POSTING_BYTES / 64);
        probes = options.vector() == 0 ? List.of() : model.embed(queries.stream().map(EmbeddingText::query).toList())
                .stream().map(v -> new Probe(ScanVector.of(v), new PriorityQueue<>(ORDER.reversed()))).toList();
    }

    TaskSearch.Snapshot select(Connection c, List<Revision> revisions, JdbcRagKeys.Policy policy)
            throws IOException, SQLException, InterruptedException {
        String vector = probes.isEmpty() ? "NULL" : """
                CASE WHEN e.payload IS NULL THEN CASE WHEN OCTET_LENGTH(e.embedding)=? THEN e.embedding END
                     ELSE (SELECT data FROM jdi_payload_v1 WHERE hash=e.payload AND OCTET_LENGTH(data)=?) END
                """;
        String text = lexical == null ? "NULL" : "CASE WHEN CHAR_LENGTH(e.chunk_json)<=262144 THEN e.chunk_json END";
        try (var page = sql(c, "SELECT e.seq," + vector + "," + text
                + " FROM jdi_entry_v1 e WHERE e.job_id=? AND e.seq>=? AND e.seq<? ORDER BY e.seq LIMIT " + PAGE)) {
            int first = 1;
            if (!probes.isEmpty()) {
                page.setInt(first++, vectorBytes);
                page.setInt(first++, vectorBytes);
            }
            for (var revision : revisions) {
                page.setObject(first, revision.job);
                int next = 0;
                while (next < revision.count) {
                    if (Thread.interrupted()) throw new InterruptedException();
                    page.setInt(first + 1, next);
                    page.setInt(first + 2, next + PAGE);
                    try (var rows = page.executeQuery()) {
                        int end = Math.min(revision.count, next + PAGE);
                        while (next < end) {
                            if (!rows.next() || rows.getInt(1) != next) throw new IOException("Missing task chunk");
                            collect(revision, next++, rows.getBytes(2), rows.getString(3));
                        }
                        if (rows.next()) throw new IOException("Excess task chunks");
                    }
                }
            }
        }
        var selected = candidates();
        var snapshot = new TaskSearch.Snapshot(policy, evidenceBudget);
        read(c, revisions, selected, snapshot);
        return snapshot;
    }

    private void collect(Revision revision, int ordinal, byte[] bytes, String text) throws IOException {
        UUID id = TaskSearch.key(revision.source, revision.generation, ordinal);
        if (locations.put(id, new Location(revision, ordinal)) != null) throw new IOException("Duplicate task chunk");
        if (lexical != null) lexical.add(id, decode(text, ordinal).text());
        if (probes.isEmpty()) return;
        var stored = ScanVector.decode(bytes);
        for (var probe : probes) {
            var match = new VectorStore.Match(id, probe.vector.similarity(stored));
            var heap = probe.window;
            if (heap.size() == options.plan().window() && ORDER.compare(match, heap.element()) >= 0) continue;
            heap.add(match);
            if (heap.size() > options.plan().window()) heap.remove();
        }
    }

    private static DocumentChunk decode(String text, int ordinal) throws IOException {
        if (text == null) throw new IOException("Task chunk exceeds scan page budget");
        var chunk = JSON.readValue(text, DocumentChunk.class);
        if (chunk == null || chunk.text() == null || chunk.ordinal() != ordinal) throw new IOException("Mismatched task ordinal");
        return chunk;
    }

    private Map<Revision, BitSet> candidates() {
        var words = new HashMap<String, List<VectorStore.Match>>();
        var vectors = new HashMap<String, List<VectorStore.Match>>();
        for (int i = 0; i < queries.size(); i++) {
            var q = queries.get(i);
            if (lexical != null) words.put(q, lexical.retrieve(q, options.plan().window()));
            if (!probes.isEmpty()) vectors.put(q, probes.get(i).window.stream().sorted(ORDER).toList());
        }
        if (lexical != null) lanes.add(new Retrieval.Lane(options.lexical(), (q, limit) -> words.get(q)));
        if (!probes.isEmpty()) lanes.add(new Retrieval.Lane(options.vector(), (q, limit) -> vectors.get(q)));
        var selected = new HashMap<Revision, BitSet>();
        int radius = options.plan().neighbors();
        var windows = java.util.stream.Stream.concat(words.values().stream(), vectors.values().stream());
        windows.flatMap(List::stream).forEach(hit -> {
            var at = locations.get(hit.id());
            selected.computeIfAbsent(at.revision, _ -> new BitSet()).set(Math.max(0, at.ordinal - radius),
                    Math.min(at.revision.count, at.ordinal + radius + 1));
        });
        return selected;
    }

    private void read(Connection c, List<Revision> revisions, Map<Revision, BitSet> selected,
                             TaskSearch.Snapshot snapshot) throws SQLException, IOException {
        // SearchPlan holds token sets for at most one fused window. Charge the largest possible window.
        var tokenCosts = new PriorityQueue<Long>();
        try (var s = sql(c, """
                SELECT chunk_json,provenance FROM jdi_entry_v1 WHERE job_id=? AND seq=?
                AND CHAR_LENGTH(chunk_json)<=262144 AND COALESCE(CHAR_LENGTH(provenance),0)<=1048576
                """)) {
            for (var rev : revisions) {
                var indices = selected.get(rev);
                if (indices == null) continue;
                s.setObject(1, rev.job);
                for (int i = indices.nextSetBit(0); i >= 0; i = indices.nextSetBit(i + 1)) {
                    s.setInt(2, i);
                    try (var rows = s.executeQuery()) {
                        if (!rows.next()) throw new IOException("Missing selected task evidence");
                        var chunk = decode(rows.getString(1), i);
                        tokenCosts.add(96L * Bm25.tokens(chunk.text()).size());
                        if (tokenCosts.size() > options.plan().window()) tokenCosts.remove();
                        snapshot.add(new TaskSearch.Chunk(chunk.id(), rev.source, rev.generation, i,
                                chunk.text(), Objects.toString(rows.getString(2), "{}")), List.of());
                    }
                }
            }
        }
        snapshot.charge(tokenCosts.stream().mapToLong(Long::longValue).sum());
    }

    List<TaskSearch.Result> byIdentity(TaskSearch.Snapshot snapshot) throws IOException, InterruptedException {
        return snapshot.byIdentity(queries.getFirst(), options, lanes);
    }

    List<TaskSearch.Result> rank(TaskSearch.Snapshot snapshot, Retrieval.Reranker reranker)
            throws IOException, InterruptedException {
        return snapshot.rankWith(queries.getFirst(), options, ignored -> lanes, reranker);
    }
}
