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
        if (values.length != other.values.length) throw new IOException("invalid stored dimensions");
        return similarity(other.values, 0, other.squared);
    }

    /** A bounded, contiguous group of adjacent vectors from a single snapshot. */
    public static final class Block {
        private final int dimensions;
        private final float[] data;
        private final double[] norms;

        public Block(int dimensions, int count) {
            if (dimensions < 1 || count < 1) throw new IllegalArgumentException();
            this.dimensions = dimensions;
            data = new float[Math.multiplyExact(dimensions, count)];
            norms = new double[count];
        }

        public void set(int index, ScanVector vector) throws IOException {
            if (vector.values.length != dimensions) throw new IOException("invalid stored dimensions");
            System.arraycopy(vector.values, 0, data, index * dimensions, dimensions);
            norms[index] = vector.squared;
        }

        public double score(int index, ScanVector query) throws IOException {
            if (query.values.length != dimensions) throw new IOException("invalid stored dimensions");
            return query.similarity(data, index * dimensions, norms[index]);
        }
    }

    private double similarity(float[] b, int base, double norm) throws IOException {
        // Independent accumulators avoid a long dependency chain on wide embeddings.
        double x = 0, y = 0, z = 0, w = 0;
        int i = 0;
        for (; i <= values.length - 4; i += 4) {
            x += (double) values[i] * b[base + i];
            y += (double) values[i + 1] * b[base + i + 1];
            z += (double) values[i + 2] * b[base + i + 2];
            w += (double) values[i + 3] * b[base + i + 3];
        }
        double dot = (x + y) + (z + w);
        for (; i < values.length; i++) dot += (double) values[i] * b[base + i];
        double score = dot / Math.sqrt(squared * norm);
        if (!Double.isFinite(score)) throw new IOException("invalid cosine");
        return Math.clamp(score, -1, 1);
    }
}
