package dev.docindex.app;

import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_MODEL", matches = ".+")
class OllamaLiveIT {
    @Test
    void probesTheModelAndEmbedsRealTextWithoutADatabase() throws Exception {
        String endpoint = System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL", "http://127.0.0.1:11434");
        String modelId = System.getenv("DOCINDEX_TEST_OLLAMA_MODEL");
        try (var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var client = new OllamaEmbeddingClient(URI.create(endpoint), transport, Duration.ofSeconds(60),
                    4 * 1024 * 1024, 16, 1);
            var profile = client.probe(modelId);
            assertEquals(modelId, profile.modelId());
            assertTrue(profile.dimensions() > 0);
            var single = client.embedMeasured(profile, List.of("Rated pressure 001.50 bar"));
            if (modelId.equals("all-minilm:22m")) {
                assertEquals(512, client.contextLength(profile));
                assertTrue(single.actualTokens() > 0);
            }
            var result = client.embedMeasured(profile, List.of("Rated pressure 001.50 bar", "原生文档解析验证"));
            org.junit.jupiter.api.Assertions.assertNull(result.actualTokens());
            var embeddings = result.vectors();
            assertEquals(2, embeddings.size());
            assertEquals(profile.dimensions(), embeddings.getFirst().size());
            assertEquals(profile.dimensions(), embeddings.getLast().size());
            assertNotEquals(embeddings.getFirst(), embeddings.getLast());
        }
    }
}
