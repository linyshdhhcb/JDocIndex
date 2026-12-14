package dev.docindex.parser.xberg;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PageCacheTest {
    @Test void isolatesAndRepairs(@TempDir Path dir) throws Exception {
        var cache = new PageCache(dir, "snapshot:profile");
        var image = Files.writeString(dir.resolve("image"), "pixels");
        assertEquals("first", cache.read(2, image, p -> "first"));
        assertEquals("first", cache.read(2, image, p -> fail()));
        try (var files = Files.newDirectoryStream(dir, "*.page")) {
            Files.writeString(files.iterator().next(), "corrupt");
        }
        assertEquals("fixed", cache.read(2, image, p -> "fixed"));
        assertEquals("other", new PageCache(dir, "snapshot:new").read(2, image, p -> "other"));
        assertEquals("changed", cache.read(2, Files.writeString(image, "new"), p -> "changed"));
        assertEquals("", cache.read(3, image, p -> ""));
        assertEquals("retry", cache.read(3, image, p -> "retry"));
    }
}
