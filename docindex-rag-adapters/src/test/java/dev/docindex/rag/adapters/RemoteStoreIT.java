package dev.docindex.rag.adapters;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.VectorStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class RemoteStoreIT {
    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_STORE", matches = ".+")
    void remoteLifecycle(@TempDir Path dir) throws Exception {
        String backend = System.getenv("DOCINDEX_TEST_STORE");
        var model = EmbeddingModel.characterNgrams(128);
        var split = Splitters.recursive(64);
        try (var http = HttpClient.newHttpClient()) {
            var endpoint = new JsonEndpoint(URI.create(System.getenv("DOCINDEX_TEST_STORE_URL")), http,
                    System.getenv("DOCINDEX_TEST_STORE_KEY"), Duration.ofSeconds(60), 2);
            var remote = new AtomicReference<RemoteVectors>();
            VectorStore.Factory factory = (name, dimensions) -> {
                RemoteVectors adapter = switch (backend) {
                    case "qdrant" -> new QdrantVectors(endpoint, name, dimensions);
                    case "milvus" -> new MilvusVectors(endpoint, name, dimensions);
                    case "elastic" -> new ElasticVectors(endpoint, name, dimensions);
                    default -> throw new IllegalArgumentException("unknown service");
                };
                remote.set(adapter);
                return adapter;
            };
            try {
                try (var index = RagIndex.open(dir, backend, model, factory)) {
                    index.put("a", 1, "apple orchard", split);
                    index.put("b", 1, "竹林", split);
                    index.rebuild();
                    assertEquals("b", index.nearest("竹林", 2).getFirst().passage().source());
                }
                try (var index = RagIndex.open(dir, backend, model, factory)) {
                    assertEquals(2, index.nearest("apple orchard", 5).size());
                    index.put("a", 2, "new content", split);
                    index.delete("b", 2);
                    var hits = remote.get().search(model.embed(List.of("new content")).getFirst(), 5);
                    assertEquals(1, hits.size());
                    assertEquals(1, hits.getFirst().similarity(), .001);
                    assertEquals("new content", index.nearest("new content", 1).getFirst().passage().text());
                }
            } finally {
                if (remote.get() != null) remote.get().drop();
            }
        }
    }
}
