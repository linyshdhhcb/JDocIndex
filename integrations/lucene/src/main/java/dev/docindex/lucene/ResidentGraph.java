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
record ResidentGraph(HnswGraphProvider provider, float[][] vectors) {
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
        var vectors = new float[values.size()][];
        for (int i = 0; i < vectors.length; i++) {
            if (values.nextDoc() != i) return null;
            vectors[i] = values.vectorValue().clone();
        }
        return new ResidentGraph(provider, vectors);
    }

    TopDocs search(float[] query, int breadth, int count) throws IOException {
        // Only dense, undeleted single segments qualify, so graph ordinals equal document IDs.
        var scorer = new RandomVectorScorer() {
            public float score(int ord) {
                float value = SIMD ? SimdScores.dot(query, vectors[ord]) : VectorUtil.dotProduct(query, vectors[ord]);
                return Math.max((1 + value) / 2, 0);
            }

            public int maxOrd() { return vectors.length; }
        };
        var collector = new TopKnnCollector(breadth, Integer.MAX_VALUE);
        HnswGraphSearcher.search(scorer, collector, provider.getGraph("v"), null);
        return TopDocs.merge(count, new TopDocs[]{collector.topDocs()});
    }
}
