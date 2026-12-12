package dev.docindex.rag;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddingModelTest {
    @Test void enforcesShapeAndBatchLimits() throws Exception {
        var model = new EmbeddingModel("custom", 1, 1, texts -> {
            assertEquals(1, texts.size());
            return List.of(List.of((float) texts.getFirst().length()));
        });
        assertEquals(List.of(List.of(1f), List.of(2f)), model.embed(List.of("a","bb")));
        assertTrue(model.embed(List.of()).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> model.embed(List.of(" ")));
        for (var value : List.of(Float.NaN, 0f, Float.POSITIVE_INFINITY)) {
            var broken = new EmbeddingModel("custom", 1, 1, _ -> List.of(List.of(value)));
            assertThrows(IOException.class, () -> broken.embed(List.of("a")));
        }
        var local = EmbeddingModel.characterNgrams(256);
        var pair = local.embed(List.of("中文😀", "中文😀"));
        assertEquals(1, EmbeddingModel.cosine(pair.getFirst(), pair.getLast()), 1e-6);
    }
}
