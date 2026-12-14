package dev.docindex.sdk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class LocalIndexTest {
    @Test void revisionsSurviveRestarts(@TempDir Path root) throws Exception {
        try (var index = LocalIndex.open(root, "manuals")) {
            assertTrue(index.put("pump", 1, "Pump pressure is 001.50 bar."));
            assertFalse(index.put("pump", 1, "Pump pressure is 001.50 bar."));
            assertEquals("pump", index.search("pressure", 3).getFirst().passage().source());
        }
        try (var index = LocalIndex.open(root, "manuals")) {
            assertTrue(index.search("pressure", 1).getFirst().passage().text().contains("001.50"));
            assertTrue(index.put("pump", 2, "Pump pressure is 002.75 bar."));
            assertTrue(index.search("pressure", 1).getFirst().passage().text().contains("002.75"));
            assertTrue(index.delete("pump", 3));
        }
        try (var index = LocalIndex.open(root, "manuals")) {
            assertTrue(index.search("pressure", 1).isEmpty());
        }
    }
}
