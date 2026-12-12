package dev.docindex.integration;

import dev.docindex.rag.*;
import dev.docindex.rag.adapters.RagIndex;

import java.nio.file.Files;
import java.util.List;

public final class FrameworkIT {
    public static void main(String[] args) throws Exception {
        var dir = Files.createTempDirectory("jdi-retriever-test");
        try (var index = RagIndex.open(dir, "it", EmbeddingModel.characterNgrams(128), MemoryVectors::new)) {
            index.put("manual", 1, "索引指南", Splitters.structured(128));
            SearchPort port = (q,k) -> index.search(q, k, 20, 1, 1, List.of(), null);
            var lang = new LangChainRetriever(port, 2).retrieve(dev.langchain4j.rag.query.Query.from("索引"));
            var spring = new SpringRetriever(port, 2).retrieve(new org.springframework.ai.rag.Query("索引"));
            var segment = lang.getFirst().textSegment();
            var doc = spring.getFirst();
            if (!"索引指南".equals(segment.text()) || !segment.text().equals(doc.getText())
                    || !doc.getId().equals(segment.metadata().getString("chunk_id"))
                    || !doc.getScore().equals(lang.getFirst().metadata().get(dev.langchain4j.rag.content.ContentMetadata.SCORE))) {
                throw new AssertionError("framework metadata mismatch");
            }
            System.out.println("LangChain4j and Spring AI retrieved matching text, ID and score");
        } finally {
            try (var files = Files.list(dir)) {
                for (var f : files.toList()) Files.delete(f);
            }
            Files.delete(dir);
        }
    }
}
