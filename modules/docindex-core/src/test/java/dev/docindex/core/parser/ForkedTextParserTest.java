package dev.docindex.core.parser;

import dev.docindex.api.DocxPageHint;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParserDiagnostics;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForkedTextParserTest {
    @TempDir Path root;

    @Test
    void directTextOnlyAcceptsBoundedUtf8AndVerifiesInput() throws Exception {
        var store = new LocalInputSnapshotStore(root.resolve("inputs"), 2_000_000);
        var parser = new ForkedTextParser(List.of(root.resolve("no-worker").toString()),
                root.resolve("attempts"), Duration.ofSeconds(10), 1024, 4096, true);
        String text = "# 规格\r\n压力 001.50 bar 🌍";
        var sample = store.capture(new ByteArrayInputStream(("\uFEFF" + text).getBytes(StandardCharsets.UTF_8)), "a.MD");
        assertEquals(text, parser.extract(sample).markdown());
        for (var bytes : List.of(new byte[]{-1}, new byte[]{0, 65}, new byte[1_048_577])) {
            var rejected = store.capture(new ByteArrayInputStream(bytes), "binary.txt");
            assertThrows(IOException.class, () -> parser.extract(rejected));
        }
        assertThrows(IOException.class, () -> parser.extract(capture("native")));
        Files.writeString(sample.path(), "changed");
        assertThrows(IOException.class, () -> parser.extract(sample));
    }


    @Test
    void readsValidatedMarkdownFileFromARealWorkerProcess() throws Exception {
        String markdown = "# 规格\n\n压力 001.50 bar。";
        var snapshot = capture(markdown);
        var parser = parser("copy", 4096);
        var first = parser.extract(snapshot);
        var second = parser.extract(snapshot);

        assertEquals(markdown, first.markdown());
        assertEquals(snapshot.sha256(), ParserFiles.read(first.artifact(), 4096,
                ParserFiles.Response.class).inputSha256());
        assertNotEquals(first.artifact().getParent(), second.artifact().getParent());
        assertEquals(markdown, Files.readString(snapshot.path()));
    }

    @Test
    void rejectsNativeContentMismatchDuplicatesAndTrailingDocuments() throws Exception {
        var raw = root.resolve("native-result.json");
        Files.writeString(raw, "{\"images\":[{}],\"content\":\"ok\"}");
        ParserFiles.validateNativeContent(raw, "ok");
        for (String value : List.of("{}", "{\"content\":\"wrong\"}", "{\"content\":\"ok\"}{}",
                "{\"content\":\"wrong\",\"content\":\"ok\"}", "{\"content\":\"ok\",\"images\":[")) {
            Files.writeString(raw, value);
            assertThrows(IOException.class, () -> ParserFiles.validateNativeContent(raw, "ok"));
        }
    }

    @Test
    void rejectsSnapshotChangesBeforeStartingAWorker() throws Exception {
        var snapshot = capture("ABC");
        Files.writeString(snapshot.path(), "XYZ");
        var failure = assertThrows(IOException.class, () -> parser("copy", 4096).extract(snapshot));

        assertEquals("Input snapshot SHA-256 changed", failure.getMessage());
        assertFalse(Files.exists(root.resolve("attempts")));
    }

    @Test
    void rejectsSnapshotChangesAfterWorkerExit() throws Exception {
        var failure = assertThrows(IOException.class, () -> parser("mutate", 4096).extract(capture("ABC")));
        assertEquals("Input snapshot SHA-256 changed", failure.getMessage());
    }

    @Test
    void rejectsMissingCorruptOversizedAndMismatchedResultsEvenAfterExitZero() throws Exception {
        var snapshot = capture("content");
        assertThrows(IOException.class, () -> parser("too-many-pages", 4096).extract(snapshot));
        assertThrows(IOException.class, () -> parser("missing", 4096).extract(snapshot));
        assertThrows(IOException.class, () -> parser("corrupt", 4096).extract(snapshot));
        assertThrows(IOException.class, () -> parser("oversized", 256).extract(snapshot));
        assertThrows(IOException.class, () -> parser("mismatch", 4096).extract(snapshot));
        assertThrows(IOException.class, () -> parser("wrong-version", 4096).extract(snapshot));
        assertThrows(IOException.class, () -> parser("wrong-type", 4096).extract(snapshot));
        var invalidHint = assertThrows(IOException.class, () -> parser("invalid-hint", 4096).extract(snapshot));
        assertEquals("Invalid DOCX page hint range", invalidHint.getMessage());
    }

    @Test
    void workerRejectsOversizedOutputWithoutPublishingIt() throws Exception {
        var failure = assertThrows(IOException.class,
                () -> parser("expanded", 256).extract(capture("content")));
        assertEquals("Parser worker exited with status 19", failure.getMessage());
        try (var files = Files.walk(root.resolve("attempts"))) {
            assertTrue(files.noneMatch(path -> path.endsWith(ParserFiles.RESULT)
                    || path.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void rejectsNonzeroExitEvenWhenAResultFileExists() throws Exception {
        var failure = assertThrows(ParserWorkerException.class,
                () -> parser("failed", 4096).extract(capture("content")));
        assertEquals(17, failure.process().exitCode());
        assertEquals("worker failed", ParserProcessRunnerTest.diagnostic(failure.process().stderr().text()));
    }

    private InputSnapshot capture(String content) throws IOException {
        return new LocalInputSnapshotStore(root.resolve("snapshots"), 4096)
                .capture(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), "中文.docx");
    }

    private ForkedTextParser parser(String mode, int outputLimit) {
        return parser(root.resolve("attempts"), mode, outputLimit);
    }

    static ForkedTextParser parser(Path attempts, String mode, int outputLimit) {
        return new ForkedTextParser(command(mode), attempts, Duration.ofSeconds(15), 1024, outputLimit);
    }

    @Test
    void routesOnlyPdfSnapshotsToTheLayoutWorker() throws Exception {
        var parser = new ForkedTextParser(command("copy"), root.resolve("attempts"),
                Duration.ofSeconds(15), 1024, 4096, false, command("missing"));
        assertEquals("regular", parser.extract(capture("regular")).markdown());
        var pdf = new LocalInputSnapshotStore(root.resolve("inputs"), 4096)
                .capture(new ByteArrayInputStream("%PDF-1.7".getBytes(StandardCharsets.US_ASCII)), "sample.PDF");
        assertThrows(IOException.class, () -> parser.extract(pdf));
    }

    private static List<String> command(String mode) {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.exists(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        String runtime = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"))
                + File.pathSeparator + System.getProperty("jdk.module.path", "");
        String classPath = Arrays.stream(runtime.split(Pattern.quote(File.pathSeparator)))
                .map(path -> Path.of(path).toAbsolutePath().toString()).collect(Collectors.joining(File.pathSeparator));
        return List.of(java.toString(), "-cp", classPath, Worker.class.getName(), mode);
    }

    public static final class Worker {
        public static void main(String[] args) throws Exception {
            Path attempt = Path.of("").toAbsolutePath();
            Path result = attempt.resolve(ParserFiles.RESULT);
            switch (args[0]) {
                case "copy" -> TextParserWorker.run(attempt, Files::readString);
                case "too-many-pages" -> TextParserWorker.runWithPageCoverage(attempt,
                        input -> new TextParserWorker.Content("content", new dev.docindex.api.PdfPageCoverage(2001, List.of())));
                case "missing" -> System.out.print("no file");
                case "corrupt" -> Files.writeString(result, "{\"broken\":");
                case "oversized" -> Files.writeString(result, "x".repeat(8192));
                case "mismatch" -> ParserFiles.write(result, 4096,
                        new ParserFiles.Response(ParserFiles.VERSION, "0".repeat(64), "unrelated", null,
                                ParserDiagnostics.EMPTY, List.of(), null, List.of()));
                case "wrong-version" -> {
                    var request = ParserFiles.read(attempt.resolve(ParserFiles.REQUEST), ParserFiles.REQUEST_LIMIT,
                            ParserFiles.Request.class);
                    ParserFiles.write(result, 4096, new ParserFiles.Response(99, request.inputSha256(), "content", null,
                            ParserDiagnostics.EMPTY, List.of(), null, List.of()));
                }
                case "invalid-hint" -> {
                    var request = ParserFiles.read(attempt.resolve(ParserFiles.REQUEST), ParserFiles.REQUEST_LIMIT,
                            ParserFiles.Request.class);
                    ParserFiles.write(result, 4096, new ParserFiles.Response(ParserFiles.VERSION, request.inputSha256(),
                            "content", null, ParserDiagnostics.EMPTY, List.of(new DocxPageHint(2, 0, 2048)), null, List.of()));
                }
                case "wrong-type" -> {
                    var request = ParserFiles.read(attempt.resolve(ParserFiles.REQUEST), ParserFiles.REQUEST_LIMIT,
                            ParserFiles.Request.class);
                    Files.writeString(result, "{\"version\":" + ParserFiles.VERSION + ",\"inputSha256\":\""
                            + request.inputSha256() + "\",\"markdown\":123,\"pdfPageCoverage\":null,"
                            + "\"diagnostics\":{\"warningCount\":0,\"warnings\":[],\"ocrFailureCount\":0,\"ocrFailures\":[]},"
                            + "\"docxPageHints\":[],\"pptxSlideCoverage\":null,\"xlsxSheets\":[]}");
                }
                case "mutate" -> TextParserWorker.run(attempt, input -> {
                    Files.writeString(input, "XYZ");
                    return "ABC";
                });
                case "expanded" -> {
                    try {
                        TextParserWorker.run(attempt, input -> "x".repeat(8192));
                    } catch (IOException expected) {
                        if (Files.exists(result)) {
                            throw new AssertionError("Published an oversized result", expected);
                        }
                        System.exit(19);
                    }
                }
                case "failed" -> {
                    TextParserWorker.run(attempt, Files::readString);
                    System.err.print("worker failed");
                    System.exit(17);
                }
                default -> throw new IllegalArgumentException("Unknown test mode");
            }
        }
    }
}
