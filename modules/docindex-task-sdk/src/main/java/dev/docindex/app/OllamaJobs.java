package dev.docindex.app;
import dev.docindex.app.jdbc.JobEmbeddings;
import dev.docindex.app.jdbc.JobEmbeddings.*;

import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.embedding.ollama.OllamaHttpException;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.task.TaskStore.CollectionProfile;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class OllamaJobs {
    private OllamaJobs() {}
    public static JobEmbeddings nativeClient(OllamaEmbeddingClient client) {
        Objects.requireNonNull(client);
        return new JobEmbeddings() {
            public String provider() { return "ollama"; }
            public Profile probe(String name) throws IOException, InterruptedException {
                var p = client.probe(name);
                return new Profile(p.modelId(), p.digest(), p.dimensions());
            }
            private OllamaEmbeddingClient.Profile nativeProfile(Profile p) {
                return new OllamaEmbeddingClient.Profile(p.modelId(), p.digest(), p.dimensions());
            }
            public void verifyProfile(Profile p) throws IOException, InterruptedException {
                client.verifyProfile(nativeProfile(p));
            }
            public Integer contextLength(Profile p) throws IOException, InterruptedException {
                return client.contextLength(nativeProfile(p));
            }
            public Batch embedMeasured(Profile p, List<String> input) throws IOException, InterruptedException {
                try {
                    var result = client.embedMeasured(nativeProfile(p), input);
                    return new Batch(result.vectors(), result.actualTokens());
                } catch (OllamaHttpException e) {
                    if (e.inputTooLong()) throw new TooLong();
                    throw e;
                }
            }
        };
    }

}
