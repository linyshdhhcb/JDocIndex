import com.sun.net.httpserver.HttpServer;
import dev.docindex.app.JDocIndex;
import dev.docindex.rag.*;
import dev.docindex.rag.adapters.DifyKnowledge;
import dev.docindex.rag.adapters.RagIndex;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

/** Standalone SDK consumer. Use only documents cleared for automatic indexing. */
public final class RagConsumer {
    public static void main(String[] args) throws Exception {
        if (args.length < 4 || args.length > 5) {
            throw new IllegalArgumentException("file private-directory revision query [loopback-port]");
        }
        var file = Path.of(args[0]);
        var work = Path.of(args[1]);
        long revision = Long.parseLong(args[2]);
        var model = EmbeddingModel.characterNgrams(512);
        var splitter = Splitters.parentChild(Splitters.structured(1800), Splitters.recursive(320));
        try (var processor = JDocIndex.processor(JDocIndex.Options.defaults());
             var index = RagIndex.open(work.resolve("index"), "demo/manual/local-v1", model, MemoryVectors::new)) {
            var parsed = processor.process(file, work.resolve("artifacts"));
            String markdown = Files.readString(parsed.resolve("document.md"));
            index.put(file.getFileName().toString(), revision, markdown, splitter);
            SearchPort port = (query, k) -> index.search(query, k, Math.max(30, k),
                    1, 1, List.of(), Retrieval.phraseBoost(.2));
            var hits = port.search(args[3], 3);
            for (var hit : hits) {
                var passage = hit.passage();
                System.out.printf("%s [%d,%d) %.4f%n%s%n", passage.source(), passage.span().start(),
                        passage.span().end(), hit.score(), passage.text());
            }
            if (hits.isEmpty()) throw new IllegalStateException("no indexed passages");
            if (args.length == 5) serve(port, Integer.parseInt(args[4]));
        }
    }

    private static void serve(SearchPort port, int listen) throws Exception {
        String token = System.getenv("DIFY_KEY");
        if (token == null || token.length() < 32) throw new IllegalArgumentException("Set a strong DIFY_KEY");
        var handler = new DifyKnowledge("manual", token, port, 4);
        var stop = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", listen), 32);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(executor);
            server.createContext("/retrieval", handler);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                stop.countDown();
                try { closed.await(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }));
            server.start();
            System.out.println("Dify manual on loopback port " + server.getAddress().getPort());
            try { stop.await(); }
            finally { server.stop(1); }
        } finally {
            closed.countDown();
        }
    }
}
