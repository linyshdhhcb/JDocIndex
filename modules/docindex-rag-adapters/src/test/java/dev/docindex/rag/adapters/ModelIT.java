package dev.docindex.rag.adapters;

import dev.docindex.embedding.openai.OpenAiModels;
import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.embedding.ollama.OllamaModels;
import dev.docindex.rag.EmbeddingModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ModelIT {
    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_OLLAMA_URL", matches = ".+")
    void compareNativeAndCompatibleBatches() throws Exception {
        var url = URI.create(System.getenv("DOCINDEX_TEST_OLLAMA_URL"));
        var name = System.getenv("DOCINDEX_TEST_OLLAMA_MODEL");
        try (var http = HttpClient.newHttpClient()) {
            var timeout = Duration.ofSeconds(60);
            var nativeModel = OllamaModels.open(new OllamaEmbeddingClient(url, http, timeout, 4000000, 8, 2), name, 2);
            var api = OpenAiModels.open(new JsonEndpoint(url.resolve("/v1/"), http, null, timeout, 2),
                    name, "test", nativeModel.dimensions(), 2);
            var texts = List.of("a red kite", "冬季天气", "graph database");
            var a = nativeModel.embed(texts);
            var b = api.embed(texts);
            for (int i = 0; i < texts.size(); i++) assertTrue(EmbeddingModel.cosine(a.get(i), b.get(i)) > .999);
            var writer = new java.io.StringWriter();
            var splitter = dev.docindex.rag.Splitters.semantic(api, 128, .999);
            String document = "A red kite.冬季天气。";
            assertEquals(2, ChunkExport.jsonLines("doc", document, splitter, writer));
            var lines = writer.toString().lines().toList();
            assertEquals("冬季天气。", AdapterJson.JSON.readTree(lines.getLast()).path("text").asText());
            assertTrue(EmbeddingModel.cosine(a.getFirst(), b.getLast()) < .99);
            assertThrows(java.io.IOException.class, () -> OpenAiModels.open(
                    new JsonEndpoint(url.resolve("/v1/"), http, null, timeout, 1), name, "test", 3, 1).embed(texts));
        }
    }
}
