package dev.docindex.sdk;

import dev.docindex.rag.ChunkStrategy;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.MemoryVectors;
import dev.docindex.rag.Retrieval;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.adapters.RagIndex;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Persistent single-writer index for approved text. Keep one instance per private directory.
 * Reuse it across queries and close it on shutdown. No database or model server is required.
 */
public final class LocalIndex implements AutoCloseable {
    private final RagIndex index;
    private final ChunkStrategy splitter;

    private LocalIndex(RagIndex index, ChunkStrategy splitter) {
        this.index = index;
        this.splitter = splitter;
    }

    /** Open or recover a local index with character n-grams and parent/child chunks. */
    public static LocalIndex open(Path directory, String collection) throws IOException, InterruptedException {
        return open(directory, collection, EmbeddingModel.characterNgrams(512),
                Splitters.parentChild(Splitters.structured(1800), Splitters.recursive(320)));
    }

    /** The caller owns the model. Use a new directory when changing the embedding or chunking scheme. */
    public static LocalIndex open(Path directory, String collection, EmbeddingModel model, ChunkStrategy splitter)
            throws IOException, InterruptedException {
        Objects.requireNonNull(splitter);
        if (collection == null || collection.isBlank()) throw new IllegalArgumentException("collection required");
        return new LocalIndex(RagIndex.open(directory, collection, model, MemoryVectors::new), splitter);
    }

    /** Publish reviewed text. Increase the revision when changing the text of a source. */
    public boolean put(String source, long revision, String text) throws IOException, InterruptedException {
        return index.put(source, revision, text, splitter);
    }

    /** Combine BM25 and vector retrieval, then boost exact phrases. */
    public List<Retrieval.Hit> search(String query, int limit) throws IOException, InterruptedException {
        return index.search(query, limit, Math.max(30, limit), 1, 1, List.of(), Retrieval.phraseBoost(.2));
    }

    /** Record a deletion at a newer revision. */
    public boolean delete(String source, long revision) throws IOException, InterruptedException {
        return index.delete(source, revision);
    }

    /** Release the write lock and the underlying search resources. */
    @Override public void close() throws IOException {
        index.close();
    }
}
