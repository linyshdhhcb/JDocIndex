package dev.docindex.app;

import dev.docindex.cli.DocIndexMain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MarkdownStagesTest {
    @TempDir Path root;

    private Path run(String command, Path file) throws Exception {
        return DocIndexMain.execute(new String[]{command, file.toString(), "--out", root.resolve("output").toString()});
    }

    @Test void cleaningAndRawChunkingAreIndependent() throws Exception {
        var json = new ObjectMapper();
        String text = "pres\u00ad\r\nsure 001.50 bar";
        Path input = Files.writeString(root.resolve("示例 文件.md"), text);
        Path clean = run("clean", input);
        var entry = json.readTree(clean.resolve("cleaned.json").toFile()).path("blocks").get(0);
        assertEquals(text, entry.path("rawContent").asText());
        assertEquals("pressure 001.50 bar", entry.path("cleanedContent").asText());
        assertFalse(Files.exists(clean.resolve("chunks.jsonl")));
        Path chunk = run("chunk", input);
        var result = json.readTree(Files.readString(chunk.resolve("chunks.jsonl")));
        assertEquals(text, result.path("text").asText());
        assertEquals(text.length(), result.path("sourceRanges").get(0).path("markdownEnd").asInt());
        assertFalse(Files.exists(chunk.resolve("cleaned.json")));
        assertFalse(Files.exists(chunk.resolve("parser-result.json")));
        assertEquals(text, Files.readString(input));
        assertEquals(Files.readString(chunk.resolve("chunks.jsonl")),
                Files.readString(run("chunk", input).resolve("chunks.jsonl")));
    }

    @Test void rejectsBinaryDocumentsAndInvalidUtf8() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> run("chunk", Files.writeString(root.resolve("a.pdf"), "PDF")));
        assertThrows(IOException.class, () -> run("clean", Files.write(root.resolve("broken.md"), new byte[]{(byte)0xff})));
    }
}
