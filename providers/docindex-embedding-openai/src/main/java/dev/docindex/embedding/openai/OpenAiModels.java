package dev.docindex.embedding.openai;

import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.http.json.ModelOutput;
import dev.docindex.http.json.SiliconFlow;
import dev.docindex.rag.EmbeddingModel;

import java.util.Map;

public final class OpenAiModels {
    private OpenAiModels() {}

    /** base ends at e.g. /v1/. Revision must change whenever an alias is repointed. */
    public static EmbeddingModel open(JsonEndpoint endpoint, String model, String revision, int dimensions, int batch) {
        if (SiliconFlow.EMBEDDING.equals(model)) throw new IllegalArgumentException("guarded provider required");
        if (model.isBlank() || revision.isBlank()) throw new IllegalArgumentException("model and revision required");
        String identity = "openai:" + endpoint.origin().length() + ":" + endpoint.origin()
                + model.length() + ":" + model + revision;
        return new EmbeddingModel(identity, dimensions, batch, input -> {
            var response = endpoint.call("POST", "embeddings", Map.of("model", model, "input", input,
                    "encoding_format", "float"), "Bearer");
            return ModelOutput.vectors(response, input.size(), dimensions);
        });
    }

    /** The supplied client is scoped to one authorized operation and its outer deadline. */
    public static EmbeddingModel siliconFlow(SiliconFlow endpoint, String revision, int dimensions, int batch) {
        if (revision == null || revision.isBlank()) throw new IllegalArgumentException("revision required");
        var identity = "openai:" + SiliconFlow.BASE.length() + ":" + SiliconFlow.BASE
                + SiliconFlow.EMBEDDING.length() + ":" + SiliconFlow.EMBEDDING + revision;
        return new EmbeddingModel(identity, dimensions, batch, input -> endpoint.embed(input, dimensions));
    }
}
