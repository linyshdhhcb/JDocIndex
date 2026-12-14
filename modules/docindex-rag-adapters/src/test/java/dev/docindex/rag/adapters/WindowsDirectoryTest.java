package dev.docindex.rag.adapters;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsDirectoryTest {
    @Test @EnabledOnOs(OS.WINDOWS)
    void flushesDirectoryAndFailsOnMissingHandle(@TempDir Path root) throws Exception {
        var dir = Files.createDirectory(root.resolve("目录 with spaces"));
        WindowsDirectory.flush(dir);
        Files.delete(dir);
        assertThrows(java.io.IOException.class, () -> WindowsDirectory.flush(dir));
    }
}
