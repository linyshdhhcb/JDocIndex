package dev.docindex.rag.jdbc.internal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScanVectorTest {
    @Test void matchesScalarCosineIncludingTails() throws IOException {
        var random = new SplittableRandom(912);
        for (int size : new int[]{1, 2, 3, 4, 5, 65, 126, 383, 384, 1024}) {
            var left = new ArrayList<Float>();
            var right = ByteBuffer.allocate(size * Float.BYTES);
            double dot = 0, a = 0, b = 0;
            for (int i = 0; i < size; i++) {
                double x = random.nextFloat(-1, 1);
                double y = random.nextFloat(-1, 1);
                left.add((float) x);
                right.putFloat((float) y);
                a += x * x;
                b += y * y;
                dot += x * y;
            }
            var score = ScanVector.of(left).similarity(ScanVector.decode(right.array()));
            assertEquals(dot / Math.sqrt(a * b), score, 1e-12);
        }
    }

    @Test void contiguousStoragePreservesScoresAndRejectsDimensionChanges() throws IOException {
        var a = ScanVector.of(List.of(1f, 2f, 3f, 4f, 5f));
        var b = ScanVector.of(List.of(9f, -2f, 0f, 5f, -3f));
        var block = new ScanVector.Block(5, 2);
        block.set(0, a);
        block.set(1, b);
        assertEquals(a.similarity(a), block.score(0, a));
        assertEquals(a.similarity(b), block.score(1, a));
        assertThrows(IOException.class, () -> block.set(1, ScanVector.of(List.of(1f))));
        assertThrows(IOException.class, () -> block.score(0, ScanVector.of(List.of(1f))));
    }

    @Test void rejectsInvalidPayloadsAndUndefinedScores() {
        var vector = ScanVector.of(List.of(1f));
        assertThrows(IOException.class, () -> ScanVector.decode(null));
        assertThrows(IOException.class, () -> ScanVector.decode(new byte[3]));
        assertThrows(IOException.class, () -> vector.similarity(ScanVector.of(List.of(1f, 2f))));
        assertThrows(IOException.class, () -> vector.similarity(ScanVector.of(List.of(0f))));
        assertThrows(IOException.class, () -> vector.similarity(ScanVector.of(List.of(Float.NaN))));
    }
}
