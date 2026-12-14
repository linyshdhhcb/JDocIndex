package dev.docindex.rag.adapters;

import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.rag.Retrieval;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Compatible with services accepting POST rerank and returning indexed relevance_score rows. */
public record HttpReranker(JsonEndpoint endpoint, String model) implements Retrieval.Reranker {
    @Override public List<Double> score(String query, List<Retrieval.Hit> candidates)
            throws IOException, InterruptedException {
        var response = endpoint.call("POST", "rerank", Map.of("query", query, "model", model,
                "documents", candidates.stream().map(h -> h.passage().text()).toList(),
                "top_n", candidates.size()), "Bearer");
        var rows = response.path("results");
        if (!rows.isArray() || rows.size() != candidates.size()) throw new IOException("incomplete rerank response");
        var scores = new ArrayList<Double>(Collections.nCopies(rows.size(), null));
        for (var row : rows) {
            var index = row.path("index");
            var value = row.path("relevance_score");
            if (!index.isIntegralNumber() || !index.canConvertToInt() || index.intValue() < 0
                    || index.intValue() >= rows.size() || scores.get(index.intValue()) != null || !value.isNumber()
                    || !(value.doubleValue() >= 0 && value.doubleValue() <= 1)) throw new IOException("invalid rerank row");
            scores.set(index.intValue(), value.doubleValue());
        }
        return List.copyOf(scores);
    }
}
