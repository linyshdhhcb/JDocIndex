package dev.docindex.integration;

import dev.docindex.rag.SearchPort;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;

import java.util.List;
import java.util.Map;

public record LangChainRetriever(SearchPort port, int limit) implements ContentRetriever {
    @Override public List<Content> retrieve(Query query) {
        return port.unchecked(query.text(), limit).stream().map(hit -> {
            var p = hit.passage();
            var metadata = Metadata.from(Map.of("chunk_id", p.id().toString(), "source", p.source(),
                    "revision", p.revision(), "start", p.span().start(), "end", p.span().end()));
            return Content.from(TextSegment.from(p.text(), metadata), Map.of(ContentMetadata.SCORE, hit.score()));
        }).toList();
    }
}
