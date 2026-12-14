package dev.docindex.lucene;

import java.io.IOException;
import org.apache.lucene.codecs.hnsw.HnswGraphProvider;
import org.apache.lucene.codecs.perfield.PerFieldKnnVectorsFormat;
import org.apache.lucene.index.CodecReader;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.TopKnnCollector;
import org.apache.lucene.util.VectorUtil;
import org.apache.lucene.util.hnsw.HnswGraphSearcher;
import org.apache.lucene.util.hnsw.RandomVectorScorer;

/** Cache normalized vectors for a compact reader. Graph traversal still uses Lucene's HNSW. */
record ResidentGraph(HnswGraphProvider provider, float[][] vectors, float[] packed, int dimensions, int size) {
    private static final boolean SIMD = ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent();

    static ResidentGraph open(DirectoryReader reader) throws IOException {
        if (reader.leaves().size() != 1 || reader.hasDeletions()
                || !(reader.leaves().getFirst().reader() instanceof CodecReader leaf)) return null;
        var codec = leaf.getVectorReader();
        if (codec instanceof PerFieldKnnVectorsFormat.FieldsReader fields) codec = fields.getFieldReader("v");
        if (!(codec instanceof HnswGraphProvider provider)) return null;
        var values = leaf.getFloatVectorValues("v");
        if (values == null || values.size() != leaf.maxDoc()) return null;
        long budget = Math.clamp(Long.getLong("docindex.lucene.resident.mib", 32L), 0, 512) << 20;
        if ((32L + 4L * values.dimension()) * values.size() + 16 > budget) return null;
        int dimensions = values.dimension();
        var vectors = SIMD ? null : new float[values.size()][];
        var packed = SIMD ? new float[Math.multiplyExact(values.size(), dimensions)] : null;
        for (int i = 0; i < values.size(); i++) {
            if (values.nextDoc() != i) return null;
            if (SIMD) System.arraycopy(values.vectorValue(), 0, packed, i * dimensions, dimensions);
            else vectors[i] = values.vectorValue().clone();
        }
        return new ResidentGraph(provider, vectors, packed, dimensions, values.size());
    }

    TopDocs search(float[] query, int breadth, int count) throws IOException {
        if (query.length != dimensions) throw new IllegalArgumentException("incompatible vector dimensions");
        // Only dense, undeleted single segments qualify, so graph ordinals equal document IDs.
        var scorer = new RandomVectorScorer() {
            public float score(int ord) {
                float value = SIMD ? SimdScores.dot(query, packed, ord * dimensions) : VectorUtil.dotProduct(query, vectors[ord]);
                return Math.max((1 + value) / 2, 0);
            }

            public int maxOrd() { return size; }
        };
        var collector = new TopKnnCollector(breadth, Integer.MAX_VALUE);
        HnswGraphSearcher.search(scorer, collector, provider.getGraph("v"), null);
        return TopDocs.merge(count, new TopDocs[]{collector.topDocs()});
    }
}
