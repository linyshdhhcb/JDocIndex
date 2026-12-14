package dev.docindex.lucene;

import dev.docindex.app.jdbc.TaskSnapshot;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.rag.jdbc.JdbcRagIndex.ChunkKey;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.store.FSDirectory;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** Immutable HNSW snapshot. Only the privileged builder needs catalog access. */
public final class LuceneProjection implements JdbcRagIndex.Projection, AutoCloseable {
    private final FSDirectory directory;
    private final DirectoryReader reader;
    private final IndexSearcher searcher;
    private final String scope;
    private final UUID tag;
    private final boolean normalized;
    private final boolean dense;
    private final ResidentGraph resident;

    public LuceneProjection(Path path) throws IOException {
        directory = FSDirectory.open(path);
        try {
            reader = DirectoryReader.open(directory);
            try {
                var metadata = reader.getIndexCommit().getUserData();
                scope = Objects.requireNonNull(metadata.get("jdi.scope"));
                dense = "32".equals(metadata.get("jdi.connections"));
                normalized = "dot".equals(metadata.get("jdi.metric"));
                tag = UUID.fromString(metadata.get("jdi.tag"));
                searcher = new IndexSearcher(reader);
                resident = normalized ? ResidentGraph.open(reader) : null;
            } catch (IOException | RuntimeException error) {
                reader.close();
                throw error;
            }
        } catch (IOException | RuntimeException error) {
            directory.close();
            throw error;
        }
    }

    public String scopeId() { return scope; }
    public UUID generation() { return tag; }

    static IndexWriterConfig writerConfig() {
        // A wider graph costs extra build time and disk, but reduces hops on search.
        var codec = new org.apache.lucene.codecs.lucene912.Lucene912Codec() {
            private final org.apache.lucene.codecs.KnnVectorsFormat vectors =
                    new org.apache.lucene.codecs.lucene99.Lucene99HnswVectorsFormat(32, 100);

            @Override public org.apache.lucene.codecs.KnnVectorsFormat getKnnVectorsFormatForField(String field) {
                return vectors;
            }
        };
        return new IndexWriterConfig().setCodec(codec).setRAMBufferSizeMB(96).setCommitOnClose(false);
    }

    public static void build(DataSource db, String scope, Path target) throws SQLException, IOException {
        build(db, scope, target, false);
    }

    public static void buildTasks(DataSource db, String namespace, String collection, Path target)
            throws SQLException, IOException {
        build(db, TaskSnapshot.scope(namespace, collection), target, true);
    }

    private static UUID generation(Connection c, String scope, boolean tasks) throws SQLException {
        return tasks ? TaskSnapshot.generation(c, scope) : JdbcRagIndex.generation(c, scope);
    }

    private static void build(DataSource db, String scope, Path target, boolean tasks) throws SQLException, IOException {
        UUID tag;
        try (var c = db.getConnection()) {
            tag = generation(c, scope, tasks);
            if (tag == null) throw new IOException("no versioned writes for scope");
        }
        Files.createDirectory(target);
        var config = writerConfig();
        try (var directory = FSDirectory.open(target); var writer = new IndexWriter(directory, config)) {
            String source = "";
            int ordinal = -1;
            while (true) {
                var page = new ArrayList<Document>();
                try (var c = db.getConnection(); var s = c.prepareStatement(tasks ? """
                        SELECT h.src,e.seq,COALESCE(v.data,e.embedding) FROM jdi_head_v1 h
                        JOIN jdi_entry_v1 e ON e.job_id=h.active_id LEFT JOIN jdi_payload_v1 v ON v.hash=e.payload
                        WHERE h.scope_id=? AND (h.src,e.seq)>(?,?)
                        ORDER BY h.src,e.seq LIMIT 1024
                        """ : """
                        SELECT source_id, ordinal_no, embedding FROM jdi_chunk_v1
                        WHERE scope_id=? AND (source_id,ordinal_no)>(?,?)
                        ORDER BY source_id, ordinal_no LIMIT 1024
                        """)) {
                    s.setQueryTimeout(60);
                    s.setString(1, scope);
                    s.setString(2, source);
                    s.setInt(3, ordinal);
                    try (var rows = s.executeQuery()) {
                        while (rows.next()) {
                            source = rows.getString(1);
                            ordinal = rows.getInt(2);
                            var bytes = rows.getBytes(3);
                            page.add(document(source, ordinal, bytes, true));
                        }
                    }
                }
                for (var doc : page) writer.addDocument(doc);
                if (page.size() < 1024) break;
            }
            try (var c = db.getConnection()) {
                if (!tag.equals(generation(c, scope, tasks)))
                    throw new IOException("concurrent modification, discard snapshot");
            }
            writer.setLiveCommitData(Map.of("jdi.scope", scope, "jdi.tag", tag.toString(), "jdi.metric", "dot",
                    "jdi.connections", "32").entrySet());
            writer.commit();
        }
    }

    static String fingerprint(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static Document document(String source, int ordinal, byte[] bytes, boolean normalized) throws IOException {
        if (bytes.length == 0 || bytes.length % 4 != 0 || bytes.length > 4096)
            throw new IOException("expected 1 to 1024 float dimensions");
        var vector = new float[bytes.length / 4];
        ByteBuffer.wrap(bytes).asFloatBuffer().get(vector);
        var doc = new Document();
        doc.add(new StringField("source", source, Field.Store.YES));
        doc.add(new StoredField("ordinal", ordinal));
        doc.add(new StringField("slot", source + ":" + ordinal, Field.Store.NO));
        doc.add(new StoredField("digest", fingerprint(bytes)));
        if (normalized) org.apache.lucene.util.VectorUtil.l2normalize(vector);
        doc.add(new KnnFloatVectorField("v", vector,
                normalized ? VectorSimilarityFunction.DOT_PRODUCT : VectorSimilarityFunction.COSINE));
        return doc;
    }

    public List<ChunkKey> nearest(List<Float> query, int count) throws IOException {
        float[] vector = new float[query.size()];
        for (int i = 0; i < vector.length; i++) vector[i] = query.get(i);
        // Widen graph traversal independently of the number of catalog lookups.
        if (normalized) org.apache.lucene.util.VectorUtil.l2normalize(vector);
        int breadth = Math.max(vector.length >= 256 ? 2048 : dense ? 176 : 384, count);
        var hits = resident == null || breadth >= reader.maxDoc()
                ? searcher.search(new KnnFloatVectorQuery("v", vector, breadth), count)
                : resident.search(vector, breadth, count);
        var stored = searcher.storedFields();
        var keys = new ArrayList<ChunkKey>();
        for (var hit : hits.scoreDocs) {
            var doc = stored.document(hit.doc, Set.of("source", "ordinal"));
            keys.add(new ChunkKey(doc.get("source"), doc.getField("ordinal").numericValue().intValue()));
        }
        return keys;
    }

    @Override public void close() throws IOException {
        try { reader.close(); } finally { directory.close(); }
    }
}
