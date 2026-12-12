package dev.docindex.embedding.ollama;

import dev.docindex.rag.EmbeddingModel;

import java.io.IOException;

/** Borrow the existing native client and verify its digest at each batch boundary. */
public final class OllamaModels {
    private OllamaModels() {}

    public static EmbeddingModel open(OllamaEmbeddingClient client, String model, int batchSize)
            throws IOException, InterruptedException {
        var profile = client.probe(model);
        return new EmbeddingModel("ollama:" + model + ":" + profile.digest(), profile.dimensions(), batchSize, input -> {
            client.verifyProfile(profile);
            var vectors = client.embed(profile, input);
            client.verifyProfile(profile);
            return vectors;
        });
    }
}
