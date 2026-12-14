package dev.docindex.rag.adapters;

import dev.docindex.rag.ChunkStrategy;

import java.io.IOException;
import java.io.Writer;
import java.util.Map;

public final class ChunkExport {
    private ChunkExport() {}

    /** Additive portable schema. The caller retains ownership of the writer. */
    public static int jsonLines(String source, String text, ChunkStrategy strategy, Writer output)
            throws IOException, InterruptedException {
        int ordinal = 0;
        for (var span : ChunkStrategy.checked(strategy, text)) {
            output.write(JsonEndpoint.JSON.writeValueAsString(Map.of("schema", "rag-span/v1", "source", source,
                    "ordinal", ordinal++, "span", span, "text", span.text(text))));
            output.write('\n');
        }
        return ordinal;
    }
}
