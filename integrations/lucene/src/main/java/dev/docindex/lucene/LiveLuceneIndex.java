package dev.docindex.lucene;

import dev.docindex.app.jdbc.TaskSnapshot;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.rag.jdbc.JdbcRagIndex.ChunkKey;
import org.apache.lucene.index.*;
import org.apache.lucene.store.FSDirectory;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/**
 * Query-driven incremental projection. The source/job manifest is part of the same Lucene
 * commit as its vectors. A failed refresh leaves the previous commit readable.
 */
public final class LiveLuceneIndex implements dev.docindex.app.jdbc.ProjectionProvider.Managed {
    private static final String PREFIX = "job:";
    private final DataSource db;
    private final Path directory;
    private final String scope;
    private final boolean tasks;
    private final java.util.concurrent.locks.ReadWriteLock lifecycle =
            new java.util.concurrent.locks.ReentrantReadWriteLock();
    private volatile LuceneProjection reader;
    private volatile boolean closed;
    private long indexed;
    private static final class StaleBuild extends IOException {
        StaleBuild() { super("active jobs changed while indexing"); }
    }
    private final java.util.concurrent.atomic.AtomicBoolean pending = new java.util.concurrent.atomic.AtomicBoolean();

    @Override public void refreshForQuery() throws SQLException, IOException {
        if (closed) throw new IOException("index closed");
        if (pending.get()) return;
        UUID latest = current();
        if (latest == null || latest.equals(generation()) || !pending.compareAndSet(false, true)) return;
        Thread.ofVirtual().name("docindex-lucene-refresh").start(() -> {
            try {
                try {
                    refresh();
                } catch (StaleBuild changed) {
                    // Coalesce one more generation without looping under sustained writes.
                    refresh();
                }
            } catch (StaleBuild changedAgain) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.DEBUG,
                        "Scope changed during refresh, deferring until the next query");
            } catch (SQLException | IOException | IllegalArgumentException failure) {
                if (!closed) System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Background refresh failed ({0})", failure.getClass().getSimpleName());
            } finally {
                pending.set(false);
            }
        });
    }

    public static LiveLuceneIndex tasks(DataSource db, String namespace, String collection, Path directory) {
        return new LiveLuceneIndex(db, TaskSnapshot.scope(namespace, collection), directory, true);
    }

    public static LiveLuceneIndex rag(DataSource db, JdbcRagIndex catalog, Path directory) {
        return new LiveLuceneIndex(db, catalog.scopeId(), directory, false);
    }

    private LiveLuceneIndex(DataSource db, String scope, Path directory, boolean tasks) {
        this.db = Objects.requireNonNull(db);
        this.directory = directory.toAbsolutePath().normalize();
        this.scope = scope;
        this.tasks = tasks;
    }

    @Override public String scopeId() { return scope; }
    @Override public UUID generation() {
        var active = reader;
        return active == null ? null : active.generation();
    }
    public synchronized long indexedChunks() { return indexed; }

    private UUID current(Connection c) throws SQLException {
        return tasks ? TaskSnapshot.generation(c, scope) : JdbcRagIndex.generation(c, scope);
    }

    private UUID current() throws SQLException {
        try (var c = db.getConnection()) { return current(c); }
    }

    @Override public synchronized void refresh() throws SQLException, IOException {
        if (closed) throw new IOException("index closed");
        UUID tag = generation();
        if (tag == null || !tag.equals(current())) rebuild();
    }

    private synchronized void rebuild() throws SQLException, IOException {
        if (closed) throw new IllegalStateException("index closed");
        if (reader != null && reader.generation().equals(current())) return;
        Files.createDirectories(directory);
        long added = 0;
        try (var fs = FSDirectory.open(directory);
             var writer = new IndexWriter(fs, LuceneProjection.writerConfig())) {
            var previous = new HashMap<String,String>();
            writer.getLiveCommitData().forEach(e -> previous.put(e.getKey(), e.getValue()));
            if (DirectoryReader.indexExists(fs) && (!scope.equals(previous.get("jdi.scope"))
                    || !"1".equals(previous.get("jdi.live"))))
                throw new IllegalArgumentException("not a matching live task index");
            var next = new HashMap<String,String>();
            // Never mix similarity functions in an existing field.
            boolean dense = !DirectoryReader.indexExists(fs) || "32".equals(previous.get("jdi.connections"));
            boolean normalized = !DirectoryReader.indexExists(fs) || "dot".equals(previous.get("jdi.metric"));
            UUID tag;
            try (var c = db.getConnection()) {
                c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
                c.setAutoCommit(false);
                tag = current(c);
                if (tag == null) return;
                try (var s = c.prepareStatement(tasks ? """
                        SELECT src,active_id FROM jdi_head_v1 WHERE scope_id=? AND active_id IS NOT NULL
                        """ : """
                        SELECT source_id,rev,fingerprint FROM jdi_source_v1 WHERE scope_id=?
                        """)) {
                    s.setString(1, scope);
                    try (var rows = s.executeQuery()) {
                        while (rows.next()) {
                            String version = tasks ? rows.getObject(2, UUID.class).toString()
                                    : rows.getLong(2) + ":" + rows.getString(3);
                            next.put(PREFIX + rows.getString(1), version);
                        }
                    }
                }
                c.commit();
            }
            for (var entry : previous.entrySet()) {
                var key = entry.getKey();
                if (key.startsWith(PREFIX) && !next.containsKey(key))
                    writer.deleteDocuments(new Term("source", key.substring(PREFIX.length())));
            }
            try (var old = DirectoryReader.indexExists(fs) ? DirectoryReader.open(fs) : null) {
                for (var entry : next.entrySet()) {
                    if (entry.getValue().equals(previous.get(entry.getKey()))) continue;
                    String source = entry.getKey().substring(PREFIX.length());
                    Map<Integer,String> slots = new HashMap<>();
                    if (old != null && previous.containsKey(entry.getKey())) {
                        var term = new Term("source", source);
                        var fields = old.storedFields();
                        for (var leaf : old.leaves()) {
                            var docs = leaf.reader().postings(term);
                            if (docs == null) continue;
                            var live = leaf.reader().getLiveDocs();
                            for (int id = docs.nextDoc(); id != Integer.MAX_VALUE; id = docs.nextDoc()) {
                                if (live != null && !live.get(id)) continue;
                                var doc = fields.document(leaf.docBase + id);
                                slots.put(doc.getField("ordinal").numericValue().intValue(), doc.get("digest"));
                            }
                        }
                        if (slots.containsValue(null)) {
                            writer.deleteDocuments(term);
                            slots.clear();
                        }
                    }
                    added += append(writer, source, entry.getValue(), slots, normalized);
                }
            }
            if (!tag.equals(current())) throw new StaleBuild();
            if (dense) next.put("jdi.connections", "32");
            if (normalized) next.put("jdi.metric", "dot");
            next.put("jdi.scope", scope);
            next.put("jdi.tag", tag.toString());
            next.put("jdi.live", "1");
            if (!next.equals(previous)) {
                writer.setLiveCommitData(next.entrySet());
                writer.commit();
            }
        }
        var updated = new LuceneProjection(directory);
        lifecycle.writeLock().lock();
        try {
            var old = reader;
            reader = updated;
            indexed += added;
            if (old != null) old.close();
        } finally {
            lifecycle.writeLock().unlock();
        }
    }

    private int append(IndexWriter writer, String source, String version, Map<Integer,String> slots, boolean normalized) throws SQLException, IOException {
        int cursor = -1;
        int count = 0;
        while (true) {
            int fetched = 0;
            var page = new ArrayList<org.apache.lucene.document.Document>();
            try (var c = db.getConnection(); var s = c.prepareStatement(tasks ? """
                    SELECT seq,COALESCE(v.data,e.embedding) FROM jdi_entry_v1 e LEFT JOIN jdi_payload_v1 v ON v.hash=e.payload WHERE job_id=? AND seq>? ORDER BY seq LIMIT 1024
                    """ : """
                    SELECT ordinal_no,embedding FROM jdi_chunk_v1
                    WHERE scope_id=? AND source_id=? AND ordinal_no>? ORDER BY ordinal_no LIMIT 1024
                    """)) {
                s.setQueryTimeout(60);
                if (tasks) {
                    s.setObject(1, UUID.fromString(version));
                    s.setInt(2, cursor);
                } else {
                    s.setString(1, scope);
                    s.setString(2, source);
                    s.setInt(3, cursor);
                }
                try (var rows = s.executeQuery()) {
                    while (rows.next()) {
                        cursor = rows.getInt(1);
                        fetched++;
                        var bytes = rows.getBytes(2);
                        var previous = slots.remove(cursor);
                        if (previous != null) {
                            if (previous.equals(LuceneProjection.fingerprint(bytes))) continue;
                            writer.deleteDocuments(new Term("slot", source + ":" + cursor));
                        }
                        page.add(LuceneProjection.document(source, cursor, bytes, normalized));
                    }
                }
            }
            for (var document : page) writer.addDocument(document);
            count += page.size();
            if (fetched < 1024) {
                for (int id : slots.keySet()) writer.deleteDocuments(new Term("slot", source + ":" + id));
                return count;
            }
        }
    }

    @Override public List<ChunkKey> nearest(List<Float> vector, int count) throws IOException {
        lifecycle.readLock().lock();
        try {
            if (reader == null || closed) throw new IOException("live index unavailable");
            return reader.nearest(vector, count);
        } finally {
            lifecycle.readLock().unlock();
        }
    }

    @Override public synchronized void close() throws IOException {
        lifecycle.writeLock().lock();
        try {
            if (closed) return;
            closed = true;
            if (reader != null) reader.close();
        } finally {
            lifecycle.writeLock().unlock();
        }
    }
}
