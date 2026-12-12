package dev.docindex.api;

import java.util.List;

/** A frozen paragraph slice or group with references into the Markdown artifact. */
public record DocumentChunk(String id, int ordinal, List<String> headingPath, String text,
                            String embeddingInput, String embeddingInputSha256, List<SourceRange> sourceRanges) {
    public DocumentChunk {
        headingPath = List.copyOf(headingPath);
        sourceRanges = List.copyOf(sourceRanges);
    }

    /** Half-open UTF-16 range in the Markdown artifact with an optional verified original PDF page. */
    public record SourceRange(int blockOrdinal, int markdownStart, int markdownEnd, Integer pdfPage) {
        public SourceRange(int blockOrdinal, int markdownStart, int markdownEnd) {
            this(blockOrdinal, markdownStart, markdownEnd, null);
        }

        public SourceRange {
            if (pdfPage != null && pdfPage < 1) {
                throw new IllegalArgumentException("A PDF page number must be positive");
            }
        }
    }

    /** Identity of the generation owning the chunk IDs. */
    public record Scope(String namespace, String collection, String sourceId, long generation) {
        public Scope {
            if (namespace == null || namespace.isBlank() || collection == null || collection.isBlank()
                    || sourceId == null || sourceId.isBlank() || generation < 1) {
                throw new IllegalArgumentException("Chunk scope needs namespace, collection, source and generation");
            }
        }
    }
}
