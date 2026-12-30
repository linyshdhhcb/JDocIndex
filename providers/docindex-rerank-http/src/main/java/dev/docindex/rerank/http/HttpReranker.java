package dev.docindex.rerank.http;

import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.http.json.ModelOutput;
import dev.docindex.http.json.SiliconFlow;
import dev.docindex.rag.Retrieval;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Compatible with services accepting POST rerank and returning indexed relevance_score rows. */
public record HttpReranker(JsonEndpoint endpoint, String model) implements Retrieval.Reranker {
    public HttpReranker {
        if (SiliconFlow.RERANK.equals(model)) throw new IllegalArgumentException("guarded provider required");
    }

    public static Retrieval.Reranker siliconFlow(SiliconFlow endpoint) {
        return (query, hits) -> endpoint.rerank(query, hits.stream().map(h -> h.passage().text()).toList());
    }

    @Override public List<Double> score(String query, List<Retrieval.Hit> candidates)
            throws IOException, InterruptedException {
        var response = endpoint.call("POST", "rerank", Map.of("query", query, "model", model,
                "documents", candidates.stream().map(h -> h.passage().text()).toList(),
                "top_n", candidates.size()), "Bearer");
        try {
            return ModelOutput.scores(response, candidates.size());
        } catch (IOException malformed) {
            throw new Retrieval.InvalidScores();
        }
    }
}
