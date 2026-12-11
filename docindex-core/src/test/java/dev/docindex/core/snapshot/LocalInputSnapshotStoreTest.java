package dev.docindex.core.snapshot;

import dev.docindex.api.InputSnapshot;
import dev.docindex.api.InputTooLargeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LocalInputSnapshotStoreTest {
    @TempDir
    Path directory;

    @Test
    void capturesStableBytesAndKeepsRepeatedImportsSeparate() throws IOException {
        Path original = Files.writeString(directory.resolve("manual.DOCX"), "abc");
        LocalInputSnapshotStore store = new LocalInputSnapshotStore(directory.resolve("snapshots"), 3);

        InputSnapshot first = store.capture(original);
        Files.writeString(original, "def");
        InputSnapshot second = store.capture(original);

        assertEquals("manual.DOCX", first.originalFileName());
        assertEquals("document.docx", first.path().getFileName().toString());
        assertEquals(3, first.sizeBytes());
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", first.sha256());
        assertEquals("abc", Files.readString(first.path()));
        assertEquals("def", Files.readString(second.path()));
        assertNotEquals(first.path(), second.path());
        assertNotEquals(first.sha256(), second.sha256());
    }

    @Test
    void usesInternalPathsAndKeepsBorrowedStreamsOpen() throws IOException {
        Path root = directory.resolve("snapshots");
        LocalInputSnapshotStore store = new LocalInputSnapshotStore(root, 10);
        String name = "../../outside.pdf";
        byte[] bytes = "资料".getBytes(StandardCharsets.UTF_8);
        AtomicBoolean closed = new AtomicBoolean();
        try (InputStream input = new ByteArrayInputStream(bytes) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        }) {
            InputSnapshot snapshot = store.capture(input, name);
            assertEquals(name, snapshot.originalFileName());
            assertEquals(root, snapshot.path().getParent().getParent());
            assertEquals("document.pdf", snapshot.path().getFileName().toString());
            assertEquals("资料", Files.readString(snapshot.path()));
            assertEquals(bytes.length, snapshot.sizeBytes());
            assertFalse(closed.get());
        }
        assertTrue(closed.get());
    }

    @Test
    void rejectsOversizedStreamAndRemovesPartialBytes() throws IOException {
        Path root = directory.resolve("snapshots");
        LocalInputSnapshotStore store = new LocalInputSnapshotStore(root, 16 * 1024);
        InputStream input = new ByteArrayInputStream(new byte[16 * 1024 + 1]);

        InputTooLargeException failure = assertThrows(InputTooLargeException.class,
                () -> store.capture(input, "manual.docx"));

        assertEquals(16 * 1024, failure.limitBytes());
        assertEmpty(root);
    }

    @Test
    void propagatesReadFailureAndRemovesPartialBytes() throws IOException {
        Path root = directory.resolve("snapshots");
        LocalInputSnapshotStore store = new LocalInputSnapshotStore(root, 10);
        IOException expected = new IOException("test stream disconnected");
        InputStream input = new InputStream() {
            private boolean readFirstByte;

            @Override
            public int read() throws IOException {
                if (readFirstByte) {
                    throw expected;
                }
                readFirstByte = true;
                return 'x';
            }
        };

        assertSame(expected, assertThrows(IOException.class, () -> store.capture(input, "manual.docx")));
        assertEmpty(root);
    }

    private static void assertEmpty(Path root) throws IOException {
        try (Stream<Path> entries = Files.list(root)) {
            assertEquals(0, entries.count());
        }
    }
}
