package dev.docindex.api;

import java.util.List;
import java.util.Objects;

/** Minimal document IR whose block ranges refer to the parser's Markdown output. */
public record ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks) {
    public static final int SCHEMA_VERSION = 1;

    public ParsedDocument {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported document schema version");
        }
        Objects.requireNonNull(input, "input");
        blocks = List.copyOf(blocks);
        int previousEnd = 0;
        for (int ordinal = 0; ordinal < blocks.size(); ordinal++) {
            var block = blocks.get(ordinal);
            if (block.ordinal() != ordinal || block.markdownStart() < previousEnd) {
                throw new IllegalArgumentException("Document blocks must be ordered and non-overlapping");
            }
            previousEnd = block.markdownEnd();
        }
    }

    public enum Kind { HEADING, PARAGRAPH, OTHER }

    /** Half-open UTF-16 range in the Markdown artifact, with the exact text at that range. */
    public record Block(int ordinal, Kind kind, List<String> headingPath, String rawContent,
                        int markdownStart, int markdownEnd) {
        public Block {
            Objects.requireNonNull(kind, "kind");
            headingPath = List.copyOf(headingPath);
            Objects.requireNonNull(rawContent, "rawContent");
            if (ordinal < 0 || markdownStart < 0 || markdownEnd <= markdownStart
                    || markdownEnd - markdownStart != rawContent.length()) {
                throw new IllegalArgumentException("Invalid document block range");
            }
        }
    }
}
