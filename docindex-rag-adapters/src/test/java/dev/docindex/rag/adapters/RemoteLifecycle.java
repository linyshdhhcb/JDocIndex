package dev.docindex.rag.adapters;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.VectorStore;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Same live-service gate in Maven and when testing a packaged release without a Maven repository. */
public final class RemoteLifecycle {
    private RemoteLifecycle() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected a new test directory");
        var directory = java.nio.file.Files.createDirectory(Path.of(args[0]));
        run(directory);
        System.out.println("remoteLifecycle passed");
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }

    static void run(Path dir) throws Exception {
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
                    require("b".equals(index.nearest("竹林", 2).getFirst().passage().source()), "ranking");
                }
                try (var index = RagIndex.open(dir, backend, model, factory)) {
                    require(index.nearest("apple orchard", 5).size() == 2, "reopen");
                    index.put("a", 2, "new content", split);
                    index.delete("b", 2);
                    var hits = remote.get().search(model.embed(List.of("new content")).getFirst(), 5);
                    require(hits.size() == 1, "stale or missing vectors");
                    require(Math.abs(1 - hits.getFirst().similarity()) <= .001, "cosine score");
                    require("new content".equals(index.nearest("new content", 1).getFirst().passage().text()),
                            "replacement");
                }
            } finally {
                if (remote.get() != null) remote.get().drop();
            }
        }
    }
}
