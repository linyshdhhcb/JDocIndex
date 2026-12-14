package dev.docindex.lucene;

import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/** Loaded only with --add-modules=jdk.incubator.vector. JDBC reranks using original data. */
final class SimdScores {
    private static final VectorSpecies<Float> LANES = FloatVector.SPECIES_PREFERRED;

    private SimdScores() {}

    static float dot(float[] a, float[] b, int offset) {
        if (offset < 0 || offset > b.length - a.length) throw new IllegalArgumentException("incompatible vector dimensions");
        int upper = LANES.loopBound(a.length);
        var sum = FloatVector.zero(LANES);
        int i = 0;
        for (; i < upper; i += LANES.length()) {
            sum = FloatVector.fromArray(LANES, a, i).fma(FloatVector.fromArray(LANES, b, offset + i), sum);
        }
        float result = sum.reduceLanes(VectorOperators.ADD);
        for (; i < a.length; i++) result += a[i] * b[offset + i];
        return result;
    }
}
