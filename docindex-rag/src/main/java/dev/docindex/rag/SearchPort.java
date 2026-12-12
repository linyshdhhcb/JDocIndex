package dev.docindex.rag;

import java.io.IOException;
import java.util.List;

/** Bind a single authorized collection and search policy before exposing this port. */
@FunctionalInterface
public interface SearchPort {
    List<Retrieval.Hit> search(String query, int limit) throws IOException, InterruptedException;

    default List<Retrieval.Hit> unchecked(String query, int limit) {
        try {
            return search(query, limit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("search interrupted", e);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
