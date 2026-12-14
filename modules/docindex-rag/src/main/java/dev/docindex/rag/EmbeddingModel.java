package dev.docindex.rag;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable identity. The host owns the encoder and any clients it borrows. */
public record EmbeddingModel(String identity, int dimensions, int batchSize, Encoder encoder) {
    @FunctionalInterface
    public interface Encoder {
        List<List<Float>> encode(List<String> texts) throws IOException, InterruptedException;
    }

    public EmbeddingModel {
        if (identity == null || identity.isBlank() || dimensions < 1 || dimensions > 65536
                || batchSize < 1 || batchSize > 2048) throw new IllegalArgumentException("invalid embedding profile");
        Objects.requireNonNull(encoder);
    }

    public List<List<Float>> embed(List<String> texts) throws IOException, InterruptedException {
        var input = List.copyOf(texts);
        if (input.stream().anyMatch(String::isBlank)) throw new IllegalArgumentException("blank input");
        var output = new ArrayList<List<Float>>(input.size());
        for (int start = 0; start < input.size();) {
            int end = start + Math.min(batchSize, input.size() - start);
            var batch = encoder.encode(input.subList(start, end));
            if (batch == null || batch.size() != end - start) throw new IOException("embedding count mismatch");
            for (var vector : batch) {
                if (vector == null || vector.size() != dimensions
                        || vector.stream().anyMatch(v -> v == null || !Float.isFinite(v))
                        || vector.stream().allMatch(v -> v == 0)) throw new IOException("invalid embedding");
                output.add(List.copyOf(vector));
            }
            start = end;
        }
        return List.copyOf(output);
    }

    public static double cosine(List<Float> a, List<Float> b) {
        if (a.size() != b.size()) throw new IllegalArgumentException("dimension mismatch");
        double dot = 0, x = 0, y = 0;
        for (int i = 0; i < a.size(); i++) {
            double av = a.get(i), bv = b.get(i);
            dot += av * bv;
            x += av * av;
            y += bv * bv;
        }
        double score = dot / Math.sqrt(x * y);
        if (!Double.isFinite(score)) throw new IllegalArgumentException("invalid cosine");
        return Math.clamp(score, -1, 1);
    }

    /** Offline lexical baseline. No model downloads or inference server. */
    public static EmbeddingModel characterNgrams(int dimensions) {
        return new EmbeddingModel("char-bigram-v1", dimensions, 64, texts -> texts.stream().map(text -> {
            var counts = new float[dimensions];
            int previous = 0;
            for (int i = 0; i < text.length();) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                cp = Character.toLowerCase(cp);
                if (Character.isWhitespace(cp)) continue;
                counts[Math.floorMod(31 * previous + cp, dimensions)]++;
                previous = cp;
            }
            var vector = new ArrayList<Float>(dimensions);
            for (float value : counts) vector.add(value);
            return List.copyOf(vector);
        }).toList());
    }
}
