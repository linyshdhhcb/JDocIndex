package dev.docindex.rag.jdbc.internal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/** Decoded once per generation. Only the vector and its squared norm are retained. */
public final class ScanVector {
    private final float[] values;
    private final double squared;

    private ScanVector(float[] values) {
        this.values = values;
        double sum = 0;
        for (double x : values) sum += x * x;
        squared = sum;
    }

    public static ScanVector decode(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length % Float.BYTES != 0)
            throw new IOException("invalid stored dimensions");
        var values = new float[bytes.length / Float.BYTES];
        ByteBuffer.wrap(bytes).asFloatBuffer().get(values);
        return new ScanVector(values);
    }

    public static ScanVector of(List<Float> vector) {
        float[] values = new float[vector.size()];
        for (int i = 0; i < values.length; i++) values[i] = vector.get(i);
        return new ScanVector(values);
    }

    public int bytes() { return Float.BYTES * values.length + 32; }

    public double similarity(ScanVector other) throws IOException {
        var b = other.values;
        if (values.length != b.length) throw new IOException("invalid stored dimensions");
        double dot = 0;
        for (int i = 0; i < b.length; i++) dot += (double) values[i] * b[i];
        double score = dot / Math.sqrt(squared * other.squared);
        if (!Double.isFinite(score)) throw new IOException("invalid cosine");
        return Math.clamp(score, -1, 1);
    }
}
