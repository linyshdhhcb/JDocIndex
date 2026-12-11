package dev.docindex.app;

import dev.docindex.core.parser.ParserProcessRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocIndexNativeIT {
    @TempDir Path root;

    @Test
    void processesTheDocumentWithTheXbergChildJvm() throws Exception {
        Path input = root.resolve("sample.docx");
        try (var sample = getClass().getResourceAsStream("/fixtures/p0a-sample.docx")) {
            if (sample == null) {
                throw new IOException("Missing standalone DOCX smoke fixture");
            }
            Files.copy(sample, input);
        }

        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.exists(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        String classPath = Arrays.stream(System.getProperty("surefire.test.class.path",
                        System.getProperty("java.class.path")).split(Pattern.quote(File.pathSeparator)))
                .map(path -> Path.of(path).toAbsolutePath().toString()).collect(Collectors.joining(File.pathSeparator));
        var execution = new ParserProcessRunner().run(List.of(java.toString(), "--enable-preview", "-cp", classPath,
                        DocIndexMain.class.getName(), "process", input.toString(), "--out", root.resolve("out").toString()),
                root, Duration.ofMinutes(3), 8192);
        assertEquals(0, execution.exitCode(), execution.stderr().text());
        Path output = Path.of(execution.stdout().text().trim());
        String markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.contains("JDocIndex P0A Native Smoke"));
        assertTrue(markdown.contains("原生文档解析验证"));
        assertTrue(Files.readString(output.resolve("chunks.jsonl")).contains("原生文档解析验证"));
        assertTrue(Files.readString(output.resolve("quality-report.json")).contains("REVIEW_REQUIRED"));
    }
}
