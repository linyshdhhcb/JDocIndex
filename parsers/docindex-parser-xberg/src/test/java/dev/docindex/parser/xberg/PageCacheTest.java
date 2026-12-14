package dev.docindex.parser.xberg;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PageCacheTest {
    @Test void redactedErrors() {
        assertEquals("OCR_IO_ERROR", PdfRecovery.failureCode(new java.io.IOException("private path")));
        assertEquals("PARSER_RESOURCE_LIMIT", PdfRecovery.failureCode(new dev.docindex.api.ParserInputException(
                dev.docindex.api.ParserInputException.Reason.PARSER_RESOURCE_LIMIT, null)));
    }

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
