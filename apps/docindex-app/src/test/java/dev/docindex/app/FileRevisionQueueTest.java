package dev.docindex.app;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.MemoryVectors;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.adapters.RagIndex;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FileRevisionQueueTest {
    @Test void replayPublishedRevisionAndRestartWithoutDatabase(@TempDir Path root) throws Exception {
        var dir = root.resolve("spool");
        var strategy = Splitters.recursive(32);
        var model = EmbeddingModel.characterNgrams(128);
        try (var store = RagIndex.open(root.resolve("index"), "docs", model, MemoryVectors::new)) {
            try (var queue = new FileRevisionQueue(dir, store, strategy)) {
                queue.put("pump", 1, "pressure 012");
                queue.put("pump", 1, "pressure 012");
                assertThrows(IOException.class, () -> queue.put("pump", 1, "different"));
                assertThrows(java.nio.channels.OverlappingFileLockException.class,
                        () -> new FileRevisionQueue(dir, store, strategy));
                // Simulate interruption between publication and acknowledgement.
                store.put("pump", 1, "pressure 012", strategy);
            }
            try (var queue = new FileRevisionQueue(dir, store, strategy);
                 var worker = JDocIndex.worker(queue)) {
                worker.start(4);
                assertThrows(IOException.class, () -> queue.start(1));
                awaitDrain(dir);
                queue.put("pump", 2, "pressure 024");
                awaitDrain(dir);
                assertEquals("pressure 024", store.search("pressure", 1).getFirst().passage().text());
                queue.delete("pump", 3);
                awaitDrain(dir);
                assertTrue(store.search("pressure", 1).isEmpty());
                assertNull(worker.lastDispatchSqlState());
            }
            try (var queue = new FileRevisionQueue(dir, store, strategy);
                 var dispatcher = queue.start(1)) {
                queue.put("pump", 4, "sensitive");
                try (var files = Files.newDirectoryStream(dir, "*.job")) {
                    Files.writeString(files.iterator().next(), "corrupt");
                }
                assertThrows(IOException.class, dispatcher::dispatch);
                assertTrue(store.search("pressure", 1).isEmpty());
            }
        }
    }

    private static void awaitDrain(Path dir) throws Exception {
        for (int i = 0; i < 100; i++) {
            try (var files = Files.newDirectoryStream(dir, "*.job")) {
                if (!files.iterator().hasNext()) return;
            }
            Thread.sleep(50);
        }
        fail("Worker did not acknowledge the revision");
    }
}
