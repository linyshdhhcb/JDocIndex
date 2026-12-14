package dev.docindex.embedding.openai;

import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.rag.EmbeddingModel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class OpenAiModels {
    private OpenAiModels() {}

    /** base ends at e.g. /v1/. Revision must change whenever an alias is repointed. */
    public static EmbeddingModel open(JsonEndpoint endpoint, String model, String revision, int dimensions, int batch) {
        if (model.isBlank() || revision.isBlank()) throw new IllegalArgumentException("model and revision required");
        String identity = "openai:" + endpoint.origin().length() + ":" + endpoint.origin()
                + model.length() + ":" + model + revision;
        return new EmbeddingModel(identity, dimensions, batch, input -> {
            var response = endpoint.call("POST", "embeddings", Map.of("model", model, "input", input,
                    "encoding_format", "float"), "Bearer");
            var data = response.path("data");
            if (!data.isArray() || data.size() != input.size()) throw new IOException("embedding count mismatch");
            var rows = new ArrayList<List<Float>>(Collections.nCopies(input.size(), null));
            for (var row : data) {
                var index = row.path("index");
                var values = row.path("embedding");
                if (!index.isIntegralNumber() || !index.canConvertToInt() || index.intValue() < 0
                        || index.intValue() >= input.size() || rows.get(index.intValue()) != null
                        || !values.isArray() || values.size() != dimensions) throw new IOException("invalid embedding row");
                var vector = new ArrayList<Float>(dimensions);
                for (var value : values) {
                    if (!value.isNumber()) throw new IOException("non-numeric embedding");
                    vector.add(value.floatValue());
                }
                rows.set(index.intValue(), vector);
            }
            return rows;
        });
    }
}
