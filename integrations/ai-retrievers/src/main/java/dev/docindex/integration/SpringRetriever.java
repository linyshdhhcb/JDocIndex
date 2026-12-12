package dev.docindex.integration;

import dev.docindex.rag.SearchPort;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;

import java.util.List;
import java.util.Map;

public record SpringRetriever(SearchPort port, int limit) implements DocumentRetriever {
    @Override public List<Document> retrieve(Query query) {
        return port.unchecked(query.text(), limit).stream().map(hit -> {
            var p = hit.passage();
            return Document.builder().id(p.id().toString()).text(p.text()).score(hit.score())
                    .metadata(Map.of("source", p.source(), "revision", p.revision(),
                            "start", p.span().start(), "end", p.span().end())).build();
        }).toList();
    }
}
