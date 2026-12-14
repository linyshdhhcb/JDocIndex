package dev.docindex.rag.adapters;

import dev.docindex.vector.elasticsearch.ElasticVectors;
import dev.docindex.vector.milvus.MilvusVectors;
import dev.docindex.vector.qdrant.QdrantVectors;
import dev.docindex.vector.http.RemoteVectors;
import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.VectorStore;
import java.io.IOException;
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
                    var chunks = Splitters.recursive(4);
                    index.put("delta", 1, "aaaabbbbcccc", chunks);
                    var retained = index.nearest("aaaa", 1).getFirst().passage().id();
                    index.put("delta", 2, "ccccaaaadddd", chunks);
                    require(index.nearest("aaaa", 1).getFirst().passage().id().equals(retained), "moved id");
                    long batches = index.stats().projectedBatches();
                    index.put("delta", 3, "ddddccccaaaa", chunks);
                    require(index.stats().projectedBatches() == batches, "unnecessary reindex");
                    require(index.reconcile(false).missing() == 0, "lost reused rows");
                    var wrong = model.embed(List.of("different content")).getFirst();
                    remote.get().upsert(List.of(new VectorStore.Point(retained, wrong),
                            new VectorStore.Point(java.util.UUID.randomUUID(), wrong)));
                    var drift = new RagIndex.Drift(0, 1, 1);
                    require(index.verifyVectors(false).equals(drift), "preview drift");
                    require(index.verifyVectors(true).equals(drift), "repair drift");
                    index.delete("delta", 4);
                    index.put("a", 1, "apple orchard", split);
                    index.put("b", 1, "竹林", split);
                    index.rebuild();
                    require("b".equals(index.nearest("竹林", 2).getFirst().passage().source()), "ranking");
                }
                try (var index = RagIndex.open(dir, backend, model, factory)) {
                    require(index.nearest("apple orchard", 5).size() == 2, "reopen");
                }
                try (var unexpected = RagIndex.open(dir, backend, model, (n, d) -> {
                    throw new IOException("connection failure");
                })) { throw new AssertionError("unexpected open"); }
                catch (IOException failure) { require("connection failure".equals(failure.getMessage()), "factory failure"); }
                try (var index = RagIndex.open(dir, backend, model, factory)) {
                    require(index.stats().projectedBatches() == 0, "replayed healthy collection");
                    var first = remote.get().search(model.embed(List.of("apple orchard")).getFirst(), 1).getFirst();
                    remote.get().delete(List.of(first.id()));
                    require(index.reconcile(false).equals(new RagIndex.Audit(2, 1, 0)), "audit");
                    require(index.reconcile(true).equals(new RagIndex.Audit(2, 1, 1)), "partial repair");
                    require(index.reconcile(false).missing() == 0, "recheck");
                }
                remote.get().drop();
                try (var index = RagIndex.open(dir, backend, model, factory)) {
                    require(remote.get().createdOnOpen(), "replacement collection");
                    require(index.nearest("apple orchard", 5).size() == 2, "automatic replay");
                    index.put("a", 2, "new content", split);
                    index.delete("b", 2);
                    var hits = remote.get().search(model.embed(List.of("new content")).getFirst(), 5);
                    require(hits.size() == 1, "stale or missing vectors");
                    require(Math.abs(1 - hits.getFirst().similarity()) <= .001, "cosine score");
                    require("new content".equals(index.nearest("new content", 1).getFirst().passage().text()),
                            "replacement");
                }
                // Interrupt encoding only after a real remote batch has been acknowledged.
                var text = "x".repeat(128);
                for (var direction : List.of(RagIndex.Recovery.ROLLBACK, RagIndex.Recovery.REPLAY)) {
                    var calls = new java.util.concurrent.atomic.AtomicInteger();
                    var interrupted = new EmbeddingModel(model.identity(), model.dimensions(), 1, batch -> {
                        if (calls.incrementAndGet() == 2) throw new IOException("interrupted encoding");
                        return model.embed(batch);
                    });
                    try (var index = RagIndex.open(dir, backend, interrupted, factory)) {
                        try {
                            index.put("a", 3, text, split);
                            throw new AssertionError("expected interrupted encoding");
                        } catch (IOException e) {
                            if (!"interrupted encoding".equals(e.getMessage())) throw e;
                        }
                        require(index.stats().pending() && index.stats().projectedBatches() == 1, "partial batch");
                    }
                    try (var index = RagIndex.open(dir, backend, model, factory, direction)) {
                        boolean rollback = direction == RagIndex.Recovery.ROLLBACK;
                        var query = rollback ? "new content" : text;
                        var raw = remote.get().search(model.embed(List.of(query)).getFirst(), 5);
                        require(raw.size() == (rollback ? 1 : 2), "remote recovery count");
                        var hits = index.nearest(query, 5);
                        require(hits.size() == raw.size() && hits.stream().allMatch(hit ->
                                hit.passage().revision() == (rollback ? 2 : 3)), "recovered revision");
                    }
                }
            } finally {
                if (remote.get() != null) remote.get().drop();
            }
        }
    }
}
