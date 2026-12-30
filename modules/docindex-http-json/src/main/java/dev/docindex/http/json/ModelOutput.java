package dev.docindex.http.json;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Indexed OpenAI-compatible output, checked in full before any result can be consumed. */
public final class ModelOutput {
    private ModelOutput() {}

    private static int index(JsonNode row, List<?> target) throws IOException {
        var number = row.path("index");
        if (!number.isIntegralNumber() || !number.canConvertToInt()) throw new IOException("invalid row index");
        int i = number.intValue();
        if (i < 0 || i >= target.size() || target.get(i) != null) throw new IOException("invalid row index");
        return i;
    }

    public static List<List<Float>> vectors(JsonNode response, int count, int dimensions) throws IOException {
        var data = response.path("data");
        if (!data.isArray() || data.size() != count || dimensions < 1 || dimensions > 65536) {
            throw new IOException("invalid embedding shape");
        }
        var rows = new ArrayList<List<Float>>(Collections.nCopies(count, null));
        for (var row : data) {
            int i = index(row, rows);
            var values = row.path("embedding");
            if (!values.isArray() || values.size() != dimensions) throw new IOException("invalid embedding dimension");
            var vector = new ArrayList<Float>(dimensions);
            boolean nonzero = false;
            for (var cell : values) {
                if (!cell.isNumber() || !Float.isFinite(cell.floatValue())) throw new IOException("invalid vector");
                nonzero |= cell.floatValue() != 0;
                vector.add(cell.floatValue());
            }
            if (!nonzero) throw new IOException("zero vector");
            rows.set(i, List.copyOf(vector));
        }
        return List.copyOf(rows);
    }

    public static List<Double> scores(JsonNode response, int count) throws IOException {
        var data = response.path("results");
        if (!data.isArray() || data.size() != count) throw new IOException("invalid rerank shape");
        var scores = new ArrayList<Double>(Collections.nCopies(count, null));
        for (var row : data) {
            int i = index(row, scores);
            var cell = row.path("relevance_score");
            if (!cell.isNumber() || !(cell.doubleValue() >= 0 && cell.doubleValue() <= 1)) {
                throw new IOException("invalid relevance score");
            }
            scores.set(i, cell.doubleValue());
        }
        return List.copyOf(scores);
    }
}
