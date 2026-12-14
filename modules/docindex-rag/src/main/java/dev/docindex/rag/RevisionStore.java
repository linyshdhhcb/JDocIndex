package dev.docindex.rag;

import java.io.IOException;

/** One bound collection. Storage and lifecycle belong to the caller. */
public interface RevisionStore extends SearchPort {
    boolean put(String key, long revision, String text, ChunkStrategy strategy) throws IOException, InterruptedException;
    boolean delete(String key, long revision) throws IOException, InterruptedException;
}
