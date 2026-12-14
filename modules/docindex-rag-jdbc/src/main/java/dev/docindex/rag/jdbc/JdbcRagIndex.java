package dev.docindex.rag.jdbc;

import dev.docindex.rag.jdbc.internal.ScanVector;
import dev.docindex.rag.*;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.util.*;

/**
 * Transactional, disk-backed exact search. Hosts supply a trusted scope and grants after authentication.
 * Connections belong to the supplied pool. No driver or global catalog is retained by this adapter.
 */
public final class JdbcRagIndex implements RevisionStore {
    public enum Action { QUERY, SEARCH, PUT, DELETE,
        JOB_SUBMIT, JOB_STATUS, JOB_REVIEW, JOB_CANCEL, JOB_RETRY, JOB_DELETE, JOB_QUERY, JOB_SEARCH }
    @FunctionalInterface public interface Access {
        boolean permits(String tenant, String collection, String source, Action action);
    }

    private final DataSource db;
    private final String tenant, collection, scope;
    @FunctionalInterface interface Admission { void verify(Connection c) throws SQLException, IOException; }
    private final Admission admission;
    private final Access access;
    private final EmbeddingModel model;

    public JdbcRagIndex(DataSource db, String tenant, String collection, EmbeddingModel model, Access access) {
        this(db, tenant, collection, model, access, null);
    }

    JdbcRagIndex(DataSource db, String tenant, String collection, EmbeddingModel model, Access access,
                 Admission admission) {
        this.admission = admission;
        this.db = Objects.requireNonNull(db);
        this.tenant = key(tenant);
        this.collection = key(collection);
        this.model = Objects.requireNonNull(model);
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(model.identity()))
            throw new IllegalArgumentException("invalid model identity");
        this.access = Objects.requireNonNull(access);
        this.scope = hash(tenant, collection, model.identity(), Integer.toString(model.dimensions()));
    }

    private static String key(String value) {
        if (value.isBlank() || value.length() > 512 || !StandardCharsets.UTF_8.newEncoder().canEncode(value))
            throw new IllegalArgumentException("invalid key");
        return value;
    }

    private static String hash(String... values) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    /** Run explicitly with provisioning privileges. Versioned tables never alter the task schema. */
    public static void install(DataSource db) throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement()) {
            s.setQueryTimeout(30);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_source_v1 (
                  scope_id CHAR(64) NOT NULL, source_id CHAR(64) NOT NULL, source_key VARCHAR(512) NOT NULL,
                  rev BIGINT NOT NULL, fingerprint CHAR(64) NOT NULL, body TEXT NOT NULL,
                  PRIMARY KEY(scope_id, source_id))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_chunk_v1 (
                  scope_id CHAR(64) NOT NULL, source_id CHAR(64) NOT NULL, ordinal_no INTEGER NOT NULL,
                  start_pos INTEGER NOT NULL, end_pos INTEGER NOT NULL, parent_start INTEGER NOT NULL,
                  parent_end INTEGER NOT NULL, embedding BYTEA NOT NULL,
                  PRIMARY KEY(scope_id, source_id, ordinal_no),
                  FOREIGN KEY(scope_id, source_id) REFERENCES jdi_source_v1(scope_id, source_id))
                """);
            s.execute("""
                CREATE TABLE IF NOT EXISTS jdi_generation_v1 (
                  scope_id CHAR(64) PRIMARY KEY, tag UUID NOT NULL)
                """);
            if (!c.getAutoCommit()) c.commit();
        }
    }

    private static PreparedStatement sql(Connection c, String statement, Object... params) throws SQLException {
        var s = c.prepareStatement(statement);
        try {
            s.setQueryTimeout(30);
            for (int i = 0; i < params.length; i++) s.setObject(i + 1, params[i]);
            return s;
        } catch (SQLException e) { s.close(); throw e; }
    }

    @FunctionalInterface private interface Work<T> { T run(Connection c) throws SQLException, IOException; }

    private <T> T transaction(int isolation, Work<T> work) throws IOException {
        try (var c = db.getConnection()) {
            c.setTransactionIsolation(isolation);
            c.setAutoCommit(false);
            try {
                if (admission != null) admission.verify(c);
                var result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | IOException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        } catch (SQLException e) {
            throw new IOException("JDBC index failed, SQLState " + e.getSQLState(), e);
        }
    }

    public boolean put(String source, long revision, String text, ChunkStrategy strategy)
            throws IOException, InterruptedException {
        authorize(source, revision, Action.PUT);
        if (text.isBlank() || text.length() > 16_000_000 || !StandardCharsets.UTF_8.newEncoder().canEncode(text))
            throw new IllegalArgumentException("invalid document");
        verifyBeforeInference();
        var spans = ChunkStrategy.checked(strategy, text);
        if ((long) spans.size() * model.dimensions() > 16_000_000L)
            throw new IllegalArgumentException("vector batch exceeds document limit");
        var fingerprint = fingerprint(text, spans);
        String id = hash(source);
        boolean identical = transaction(Connection.TRANSACTION_READ_COMMITTED, c -> {
            try (var s = sql(c, "SELECT rev,fingerprint FROM jdi_source_v1 WHERE scope_id=? AND source_id=?",
                    scope, id); var rows = s.executeQuery()) {
                if (!rows.next() || rows.getLong(1) < revision) return false;
                if (rows.getLong(1) == revision && fingerprint.equals(rows.getString(2))) return true;
                throw new IllegalArgumentException("conflicting revision");
            }
        });
        if (identical) return false;
        // Snapshot only matching content before inference. Never hold a connection across model calls.
        var reusable = transaction(Connection.TRANSACTION_REPEATABLE_READ, c -> {
            var previous = new HashMap<String, byte[]>();
            String body;
            try (var s = sql(c, "SELECT body FROM jdi_source_v1 WHERE scope_id=? AND source_id=?", scope, id);
                    var rows = s.executeQuery()) {
                if (!rows.next()) return previous;
                body = rows.getString(1);
            }
            try (var s = sql(c, "SELECT start_pos,end_pos,embedding FROM jdi_chunk_v1 WHERE scope_id=? AND source_id=?",
                    scope, id); var rows = s.executeQuery()) {
                while (rows.next()) {
                    String key = body.substring(rows.getInt(1), rows.getInt(2));
                    var data = rows.getBytes(3);
                    if (data.length == model.dimensions() * Float.BYTES) previous.putIfAbsent(key, data);
                }
            }
            return previous;
        });
        var vectors = new ArrayList<byte[]>();
        for (int i = 0; i < spans.size();) {
            int end = Math.min(i + Math.min(model.batchSize(), 64), spans.size());
            var input = spans.subList(i, end).stream().map(span -> span.text(text)).toList();
            var missing = input.stream().filter(k -> !reusable.containsKey(k)).distinct().toList();
            int offset = 0;
            for (var vector : model.embed(missing)) {
                var bytes = ByteBuffer.allocate(vector.size() * Float.BYTES);
                vector.forEach(bytes::putFloat);
                reusable.put(missing.get(offset++), bytes.array());
            }
            for (var key : input) vectors.add(reusable.get(key));
            i = end;
        }
        return change(source, revision, text, spans, vectors, fingerprint);
    }

    public boolean delete(String source, long revision) throws IOException {
        authorize(source, revision, Action.DELETE);
        return change(source, revision, "", List.of(), List.of(), fingerprint("", List.of()));
    }

    private void verifyBeforeInference() throws IOException {
        if (admission == null) return;
        try (var c = db.getConnection()) { admission.verify(c); }
        catch (SQLException e) { throw new IOException("authorization unavailable", e); }
    }

    private void authorize(String source, long revision, Action action) {
        if (!access.permits(tenant, collection, key(source), action)) throw new SecurityException("access denied");
        if (revision < 1) throw new IllegalArgumentException("invalid revision");
    }

    private static String fingerprint(String text, List<ChunkStrategy.Span> spans) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(hash(text).getBytes(StandardCharsets.US_ASCII));
            var buffer = ByteBuffer.allocate(16);
            for (var span : spans) {
                buffer.clear().putInt(span.start()).putInt(span.end()).putInt(span.parentStart()).putInt(span.parentEnd());
                digest.update(buffer.array());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private boolean change(String source, long revision, String text, List<ChunkStrategy.Span> spans,
                           List<byte[]> vectors, String fingerprint) throws IOException {
        String id = hash(source);
        for (int attempt = 0; ; attempt++) {
            try {
                return transaction(Connection.TRANSACTION_READ_COMMITTED, c -> {
                    authorize(source, revision, spans.isEmpty() ? Action.DELETE : Action.PUT);
                    boolean exists;
                    try (var s = sql(c, "SELECT rev,fingerprint FROM jdi_source_v1 WHERE scope_id=? AND source_id=? FOR UPDATE",
                            scope, id); var rows = s.executeQuery()) {
                        exists = rows.next();
                        if (exists && rows.getLong(1) >= revision) {
                            if (rows.getLong(1) == revision && fingerprint.equals(rows.getString(2))) return false;
                            throw new IllegalArgumentException("conflicting revision");
                        }
                    }
                    var unchanged = new BitSet();
                    if (exists) {
                        // Compare against the actual locked revision, including concurrent publications.
                        try (var s = sql(c, """
                                SELECT ordinal_no,start_pos,end_pos,parent_start,parent_end,embedding
                                FROM jdi_chunk_v1 WHERE scope_id=? AND source_id=? AND ordinal_no<?
                                """, scope, id, spans.size()); var rows = s.executeQuery()) {
                            while (rows.next()) {
                                int i = rows.getInt(1);
                                var span = spans.get(i);
                                if (span.start() == rows.getInt(2) && span.end() == rows.getInt(3)
                                        && span.parentStart() == rows.getInt(4) && span.parentEnd() == rows.getInt(5)
                                        && Arrays.equals(vectors.get(i), rows.getBytes(6))) unchanged.set(i);
                            }
                        }
                        try (var s = sql(c, "DELETE FROM jdi_chunk_v1 WHERE scope_id=? AND source_id=? AND ordinal_no>=?",
                                scope, id, spans.size())) {
                            s.executeUpdate();
                        }
                        try (var s = sql(c, "DELETE FROM jdi_chunk_v1 WHERE scope_id=? AND source_id=? AND ordinal_no=?",
                                scope, id)) {
                            int count = 0;
                            for (int i = unchanged.nextClearBit(0); i < spans.size(); i = unchanged.nextClearBit(i + 1)) {
                                s.setInt(3, i);
                                s.addBatch();
                                if (++count % 64 == 0) s.executeBatch();
                            }
                            if (count % 64 != 0) s.executeBatch();
                        }
                        try (var s = sql(c, "UPDATE jdi_source_v1 SET rev=?,fingerprint=?,body=? WHERE scope_id=? AND source_id=?",
                                revision, fingerprint, text, scope, id)) { s.executeUpdate(); }
                    } else {
                        try (var s = sql(c, "INSERT INTO jdi_source_v1 VALUES (?,?,?,?,?,?)",
                                scope, id, source, revision, fingerprint, text)) { s.executeUpdate(); }
                    }
                    try (var s = sql(c, "INSERT INTO jdi_chunk_v1 VALUES (?,?,?,?,?,?,?,?)", scope, id)) {
                        int count = 0;
                        for (int i = 0; i < spans.size(); i++) {
                            if (unchanged.get(i)) continue;
                            var span = spans.get(i);
                            s.setInt(3, i);
                            s.setInt(4, span.start());
                            s.setInt(5, span.end());
                            s.setInt(6, span.parentStart());
                            s.setInt(7, span.parentEnd());
                            s.setBytes(8, vectors.get(i));
                            s.addBatch();
                            if (++count % 64 == 0) s.executeBatch();
                        }
                        if (count % 64 != 0) s.executeBatch();
                    }
                    try (var update = sql(c, "UPDATE jdi_generation_v1 SET tag=? WHERE scope_id=?",
                            UUID.randomUUID(), scope)) {
                        if (update.executeUpdate() == 0) {
                            try (var insert = sql(c, "INSERT INTO jdi_generation_v1 VALUES (?,?)",
                                    scope, UUID.randomUUID())) { insert.executeUpdate(); }
                        }
                    }
                    return true;
                });
            } catch (IOException failure) {
                // Two concurrent initial inserts can both see no row. Recheck the winner's revision.
                if (attempt >= 2 || !(failure.getCause() instanceof SQLException conflict)
                        || !("23505".equals(conflict.getSQLState()) || "40001".equals(conflict.getSQLState()))) throw failure;
            }
        }
    }

    private record Candidate(String id, String source, long revision, int ordinal,
                             ChunkStrategy.Span span, double score) {}
    private static final Comparator<Candidate> ORDER = Comparator.comparingDouble(Candidate::score).reversed()
            .thenComparing(Candidate::id).thenComparingInt(Candidate::ordinal);

    private record Row(String id, String source, long revision, int ordinal, ChunkStrategy.Span span, ScanVector data) {}
    private record Location(String id, String source, long revision, int ordinal, ChunkStrategy.Span span) {}

    // The builder belongs to one transaction. Its blocks are read-only after volatile publication.
    private static final class Block {
        final Location[] rows;
        final ScanVector.Block vectors;
        int size;

        Block(int dimensions, int count) {
            rows = new Location[count];
            vectors = new ScanVector.Block(dimensions, count);
        }

        void add(Row row) throws IOException {
            vectors.set(size, row.data);
            rows[size++] = new Location(row.id, row.source, row.revision, row.ordinal, row.span);
        }
    }

    private record Scan(UUID generation, List<Block> blocks) {}
    private volatile Scan scan;
    private final java.util.concurrent.atomic.AtomicBoolean warming = new java.util.concurrent.atomic.AtomicBoolean();

    /** QUERY is checked with the empty source before inference. SEARCH filters each actual source before ranking. */
    @Override public List<Retrieval.Hit> search(String query, int limit) throws IOException, InterruptedException {
        return search(query, limit, null);
    }

    public record ChunkKey(String sourceId, int ordinal) {}
    /** Refresh only after authorization and outside the SQL retrieval transaction. */
    public interface Refreshable extends Projection {
        void refresh() throws SQLException, IOException;
        default void refreshForQuery() throws SQLException, IOException { refresh(); }
    }

    private record Candidates(UUID tag, Set<ChunkKey> keys) {}

    private static Candidates candidates(Projection projection, List<Float> vector, int limit) {
        if (projection != null) {
            try {
                if (projection instanceof Refreshable live) live.refreshForQuery();
                UUID tag = projection.generation();
                if (tag != null) {
                    var keys = Set.copyOf(projection.nearest(vector, Math.min(2048, limit * 2)));
                    if (tag.equals(projection.generation())) return new Candidates(tag, keys);
                }
            } catch (IOException | SQLException failure) {
                System.getLogger(JdbcRagIndex.class.getName()).log(System.Logger.Level.WARNING,
                        "Projection unavailable, using exact search ({0})", failure.getClass().getSimpleName());
            }
        }
        return new Candidates(null, Set.of());
    }

    public interface Projection {
        String scopeId();
        UUID generation();
        List<ChunkKey> nearest(List<Float> vector, int count) throws IOException;
    }

    public String scopeId() { return scope; }

    public static UUID generation(Connection c, String scope) throws SQLException {
        try (var s = sql(c, "SELECT tag FROM jdi_generation_v1 WHERE scope_id=?", scope);
             var rows = s.executeQuery()) {
            return rows.next() ? rows.getObject(1, UUID.class) : null;
        }
    }

    /** Optional, trusted live or immutable candidate index. Authorization and scoring stay in JDBC. */
    public SearchPort accelerated(Projection projection) {
        if (!scope.equals(projection.scopeId())) throw new IllegalArgumentException("wrong projection scope");
        return (query, limit) -> search(query, limit, projection);
    }

    private List<Retrieval.Hit> search(String query, int limit, Projection projection)
            throws IOException, InterruptedException {
        if (!access.permits(tenant, collection, "", Action.QUERY)) throw new SecurityException("access denied");
        if (query.isBlank() || query.length() > 8192 || limit < 1 || limit > 1000)
            throw new IllegalArgumentException("invalid search");
        verifyBeforeInference();
        var vector = model.embed(List.of(query)).getFirst();
        var probe = ScanVector.of(vector);
        var selection = candidates(projection, vector, limit);
        var tag = selection.tag();
        var keys = selection.keys();
        return transaction(Connection.TRANSACTION_SERIALIZABLE, c -> {
            var best = new PriorityQueue<>(ORDER.reversed());
            if (keys.size() >= limit && tag.equals(generation(c, scope))) {
                try (var s = sql(c, ROWS + " AND v.source_id=? AND v.ordinal_no=?", scope)) {
                    for (var key : keys) {
                        s.setString(2, key.sourceId());
                        s.setInt(3, key.ordinal());
                        try (var rows = s.executeQuery()) {
                            if (!rows.next() || !offer(readRow(rows), probe, best, limit)) {
                                best.clear();
                                break;
                            }
                        }
                    }
                }
            }
            if (best.isEmpty()) {
                UUID current = generation(c, scope);
                var snapshot = scan;
                if (current != null && snapshot != null && current.equals(snapshot.generation)) {
                    // Authenticated snapshots contain only granted sources. The transaction has
                    // already verified the original immutable grant. Custom ACLs remain dynamic.
                    for (var block : snapshot.blocks) {
                        for (int i = 0; i < block.size; i++) {
                            if (admission == null && !access.permits(tenant, collection, block.rows[i].source, Action.SEARCH))
                                continue;
                            double score = block.vectors.score(i, probe);
                            if (best.size() == limit && score < best.element().score) continue;
                            var row = block.rows[i];
                            best.add(new Candidate(row.id, row.source, row.revision, row.ordinal, row.span, score));
                            if (best.size() > limit) best.remove();
                        }
                    }
                } else {
                    boolean warm = current != null && warming.compareAndSet(false, true);
                    try (var s = sql(c, ROWS, scope)) {
                        List<Block> buffer = warm ? new ArrayList<>() : null;
                        int capacity = Math.clamp(16384 / model.dimensions(), 1, 512);
                        long budget = Math.clamp(Long.getLong("docindex.scan.mib", 64L), 0, 1024) << 20;
                        // Account for unused slots at the tail of the last block.
                        budget -= (long) capacity * (4L * model.dimensions() + 16L);
                        if (warm) scan = null;
                        Row previous = null;
                        s.setFetchSize(Math.min(128, 1_048_576 / (model.dimensions() * Float.BYTES)));
                        try (var rows = s.executeQuery()) {
                            while (rows.next()) {
                                Row row = readRow(rows);
                                boolean allowed = offer(row, probe, best, limit);
                                if (!allowed && admission != null) continue;
                                if (buffer != null) {
                                    // Reuse adjacent source identifiers without retaining an unbounded dictionary.
                                    budget -= 192L + row.data.bytes();
                                    if (previous != null && previous.id.equals(row.id) && previous.source.equals(row.source)) {
                                        row = new Row(previous.id, previous.source, row.revision, row.ordinal, row.span, row.data);
                                    } else {
                                        budget -= 96L + 2L * (row.id.length() + row.source.length());
                                    }
                                    previous = row;
                                    if (budget < 0) buffer = null;
                                    else {
                                        if (buffer.isEmpty() || buffer.getLast().size == capacity)
                                            buffer.add(new Block(model.dimensions(), capacity));
                                        buffer.getLast().add(row);
                                    }
                                }
                            }
                        }
                        if (warm) scan = buffer == null ? null : new Scan(current, buffer);
                    } finally {
                        if (warm) warming.set(false);
                    }
                }
            }
            var documents = new HashMap<String, String>();
            var hits = new ArrayList<Retrieval.Hit>();
            for (var hit : best.stream().sorted(ORDER).toList()) {
                if (!access.permits(tenant, collection, hit.source, Action.SEARCH)) continue;
                if (!documents.containsKey(hit.id)) {
                    try (var s = sql(c, "SELECT body FROM jdi_source_v1 WHERE scope_id=? AND source_id=? AND rev=?",
                            scope, hit.id, hit.revision); var rows = s.executeQuery()) {
                        if (!rows.next()) throw new IOException("inconsistent document snapshot");
                        documents.put(hit.id, rows.getString(1));
                    }
                }
                var id = UUID.nameUUIDFromBytes(hash(scope, hit.id, Long.toString(hit.revision),
                        Integer.toString(hit.ordinal)).getBytes(StandardCharsets.US_ASCII));
                var passage = new Passage(id, hit.source, hit.revision, hit.span, documents.get(hit.id));
                hits.add(new Retrieval.Hit(passage, (hit.score + 1) / 2));
            }
            return List.copyOf(hits);
        });
    }

    private static final String ROWS = """
            SELECT v.source_id,d.source_key,d.rev,v.ordinal_no,v.start_pos,v.end_pos,
                   v.parent_start,v.parent_end,v.embedding
            FROM jdi_chunk_v1 v JOIN jdi_source_v1 d
              ON v.scope_id=d.scope_id AND v.source_id=d.source_id
            WHERE v.scope_id=?
            """;

    private static Row readRow(ResultSet rows) throws SQLException, IOException {
        return new Row(rows.getString(1), rows.getString(2), rows.getLong(3), rows.getInt(4),
                new ChunkStrategy.Span(rows.getInt(5), rows.getInt(6), rows.getInt(7), rows.getInt(8)), ScanVector.decode(rows.getBytes(9)));
    }

    private boolean offer(Row row, ScanVector probe, Queue<Candidate> best, int limit) throws IOException {
        if (!access.permits(tenant, collection, row.source, Action.SEARCH)) return false;
        double score = probe.similarity(row.data);
        if (best.size() == limit && score < best.element().score) return true;
        best.add(new Candidate(row.id, row.source, row.revision, row.ordinal, row.span, score));
        if (best.size() > limit) best.remove();
        return true;
    }
}
