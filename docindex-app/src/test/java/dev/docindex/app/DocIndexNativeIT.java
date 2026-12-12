package dev.docindex.app;

import dev.docindex.core.parser.ParserProcessRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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
        Path output = processFixture("p0a-sample.docx");
        String markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.contains("JDocIndex P0A Native Smoke"));
        assertTrue(markdown.contains("原生文档解析验证"));
        assertTrue(Files.readString(output.resolve("chunks.jsonl")).contains("原生文档解析验证"));
        assertTrue(Files.readString(output.resolve("quality-report.json")).contains("REVIEW_REQUIRED"));
    }

    @Test
    void processesDigitalPdfWithoutLosingNumericPrecision() throws Exception {
        Path output = processFixture("p0b-digital.pdf");
        assertTrue(Files.readString(output.resolve("document.md")).contains("JDocIndex PDF native smoke"));
        assertTrue(Files.readString(output.resolve("chunks.jsonl")).contains("001.50 bar"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_OCR_TESSDATA_DIR", matches = ".+")
    void recognizesChineseAndPreservesNumericPrecisionThroughTheCli() throws Exception {
        Path output = processFixture("p0b-ocr-zh.png");
        String markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.replaceAll("\\s+", "").contains("原生文档解析验证"), markdown);
        assertTrue(markdown.contains("001.50 bar"), markdown);
        assertTrue(Files.readString(output.resolve("chunks.jsonl")).contains("001.50 bar"));
    }

    private Path processFixture(String name) throws Exception {
        Path input = root.resolve(name);
        try (var sample = getClass().getResourceAsStream("/fixtures/" + name)) {
            if (sample == null) {
                throw new IOException("Missing standalone smoke fixture: " + name);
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
        return Path.of(execution.stdout().text().trim());
    }
}
