package dev.docindex.rag;

import java.util.UUID;

/** The document is shared by all children. Do not serialize it in search responses. */
public record Passage(UUID id, String source, long revision, ChunkStrategy.Span span, String document) {
    public String text() { return span.text(document); }
    public String context() { return span.parent(document); }
    @Override public String toString() { return "Passage[" + id + "]"; }
}
