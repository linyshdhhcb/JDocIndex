package dev.docindex.rag;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** One physical projection per catalog. Implementations must support idempotent writes and deletes. */
public interface VectorStore {
    record Point(UUID id, List<Float> vector) {
        public Point {
            java.util.Objects.requireNonNull(id);
            vector = List.copyOf(vector);
        }
    }
    record Match(UUID id, double similarity) {
        public Match {
            java.util.Objects.requireNonNull(id);
            if (!Double.isFinite(similarity)) throw new IllegalArgumentException("non-finite similarity");
        }
    }

    /** Optional, read-only reconciliation. Return only the identifiers found in this collection. */
    interface Inspectable extends VectorStore {
        java.util.Set<UUID> present(List<UUID> ids) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface Batch { void accept(List<Point> points) throws IOException, InterruptedException; }

    interface Auditable extends Inspectable {
        /** Enumerate the dedicated physical collection. Caller excludes concurrent writers. */
        void scan(Batch visitor) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface Factory {
        VectorStore open(String collection, int dimensions) throws IOException, InterruptedException;
    }

    void upsert(List<Point> points) throws IOException, InterruptedException;
    void delete(List<UUID> ids) throws IOException, InterruptedException;
    List<Match> search(List<Float> query, int limit) throws IOException, InterruptedException;
    /** Ephemeral adapters need a replay of the local snapshot on every open. */
    default boolean persistent() { return true; }

    /** True when opening provisioned a new physical collection. */
    default boolean createdOnOpen() { return false; }

    static String collectionName(String name) {
        if (!name.matches("di_[a-f0-9]{32}")) throw new IllegalArgumentException("invalid physical collection");
        return name;
    }
}
