import dev.docindex.rerank.http.HttpReranker;
import dev.docindex.embedding.openai.OpenAiModels;
import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.rag.*;
import dev.docindex.rag.adapters.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;

/** Paid live test. Only sends synthetic examples to the explicitly selected SiliconFlow models. */
public class SiliconFlowCheck {
    public static void main(String[] args) throws Exception {
        String key = System.getenv("SILICONFLOW_API_KEY");
        if (key == null && System.console() != null) {
            var password = System.console().readPassword("SiliconFlow test key: ");
            key = new String(password);
            Arrays.fill(password, ' ');
        }
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Missing test key");
        String question = "What is the pump pressure?";
        var texts = List.of("Bananas are yellow.", "The pump pressure is 1.50 bar.");
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()) {
            var endpoint = new JsonEndpoint(URI.create("https://api.siliconflow.cn/v1/"), http, key,
                    Duration.ofSeconds(90), 1);
            var model = OpenAiModels.open(endpoint, "Qwen/Qwen3-VL-Embedding-8B", "live",
                    4096, 3);
            var vectors = model.embed(List.of(question, texts.get(0), texts.get(1)));
            var query = vectors.getFirst();
            double negative = EmbeddingModel.cosine(query, vectors.get(1));
            double positive = EmbeddingModel.cosine(query, vectors.get(2));
            System.out.printf(Locale.ROOT, "embedding dimensions=%d match=%.5f distractor=%.5f%n",
                    query.size(), positive, negative);
            var candidates = texts.stream().map(text -> new Retrieval.Hit(new Passage(UUID.randomUUID(),
                    "test", 1, new ChunkStrategy.Span(0, text.length()), text), 0.5)).toList();
            var reranker = new HttpReranker(endpoint, "Qwen/Qwen3-VL-Reranker-8B");
            var scores = reranker.score(question, candidates);
            System.out.printf(Locale.ROOT, "rerank match=%.5f distractor=%.5f attempts=%d%n",
                    scores.get(1), scores.get(0), endpoint.stats().attempts());
            if (positive <= negative || scores.get(1) <= scores.get(0)) throw new AssertionError("ranking failed");
        }
    }
}
