package dev.docindex.vector.pgvector;

import dev.docindex.rag.VectorStore;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Dedicated pgvector projection. The host owns the DataSource and provisions the vector extension. */
public final class PgVectors implements VectorStore.Auditable {
    boolean created;
    @Override public boolean createdOnOpen() { return created; }

    private final DataSource db;
    private final String table;

    public PgVectors(DataSource db, String collection, int dimensions) throws IOException {
        this.db = db;
        table = "public." + VectorStore.collectionName(collection);
        if (dimensions < 1 || dimensions > 16000) throw new IllegalArgumentException("pgvector dimensions");
        execute(c -> {
            try (var s = c.createStatement()) {
                s.setQueryTimeout(30);
                try (var rows = s.executeQuery("SELECT to_regclass('" + table + "') IS NULL")) {
                    rows.next();
                    created = rows.getBoolean(1);
                }
                s.execute("CREATE TABLE IF NOT EXISTS " + table
                        + " (id uuid PRIMARY KEY, embedding public.vector(" + dimensions + ") NOT NULL)");
            }
        });
    }

    @Override public void scan(Batch visitor) throws IOException, InterruptedException {
        UUID after = null;
        try (var c = db.getConnection()) {
            while (true) {
                var batch = new ArrayList<Point>();
                try (var s = c.prepareStatement("SELECT id, embedding::text FROM " + table
                        + (after == null ? "" : " WHERE id>?") + " ORDER BY id LIMIT 64")) {
                    s.setQueryTimeout(30);
                    if (after != null) s.setObject(1, after);
                    try (var rows = s.executeQuery()) {
                        while (rows.next()) {
                            String text = rows.getString(2);
                            var values = java.util.Arrays.stream(text.substring(1, text.length()-1).split(","))
                                    .map(Float::valueOf).toList();
                            batch.add(new Point(rows.getObject(1, UUID.class), values));
                        }
                    }
                }
                if (batch.isEmpty()) return;
                after = batch.getLast().id();
                visitor.accept(List.copyOf(batch));
            }
        } catch (SQLException failure) { throw new IOException("Vector scan failed", failure); }
    }

    @Override public java.util.Set<UUID> present(List<UUID> ids) throws IOException {
        var found = new java.util.HashSet<UUID>();
        execute(c -> {
            try (var s = c.prepareStatement("SELECT id FROM " + table + " WHERE id = ANY (?)")) {
                s.setQueryTimeout(30);
                var values = c.createArrayOf("uuid", ids.toArray());
                try {
                    s.setArray(1, values);
                    try (var rows = s.executeQuery()) {
                        while (rows.next()) found.add(rows.getObject(1, UUID.class));
                    }
                } finally { values.free(); }
            }
        });
        return java.util.Set.copyOf(found);
    }

    @FunctionalInterface private interface Task { void run(Connection c) throws SQLException; }

    private void execute(Task task) throws IOException {
        try (var connection = db.getConnection()) {
            connection.setAutoCommit(false);
            try {
                task.run(connection);
                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        } catch (SQLException e) {
            throw new IOException("pgvector operation failed, SQLState " + e.getSQLState(), e);
        }
    }

    @Override public void upsert(List<Point> points) throws IOException {
        execute(c -> {
            try (var s = c.prepareStatement("INSERT INTO " + table + " VALUES (?, ?::public.vector)"
                    + " ON CONFLICT (id) DO UPDATE SET embedding = EXCLUDED.embedding")) {
                s.setQueryTimeout(30);
                for (var p : points) {
                    s.setObject(1, p.id());
                    s.setString(2, p.vector().toString());
                    s.addBatch();
                }
                s.executeBatch();
            }
        });
    }

    @Override public void delete(List<UUID> ids) throws IOException {
        execute(c -> {
            try (var s = c.prepareStatement("DELETE FROM " + table + " WHERE id = ?")) {
                s.setQueryTimeout(30);
                for (var id : ids) {
                    s.setObject(1, id);
                    s.addBatch();
                }
                s.executeBatch();
            }
        });
    }

    @Override public List<Match> search(List<Float> query, int limit) throws IOException {
        var result = new ArrayList<Match>();
        execute(c -> {
            try (var s = c.prepareStatement("SELECT id, embedding OPERATOR(public.<=>) ?::public.vector AS d FROM "
                    + table + " ORDER BY d, id LIMIT ?")) {
                s.setQueryTimeout(30);
                s.setString(1, query.toString());
                s.setInt(2, limit);
                try (var rows = s.executeQuery()) {
                    while (rows.next()) result.add(new Match(rows.getObject(1, UUID.class), 1 - rows.getDouble(2)));
                }
            }
        });
        return List.copyOf(result);
    }
}
