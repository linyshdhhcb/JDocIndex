package dev.docindex.core.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalDocumentProcessorTest {
    @TempDir Path root;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void retriesOnlyTransientPublicationDenials() throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var staged = Files.createDirectory(root.resolve("staged"));
        var output = root.resolve("published");
        assertEquals(output, LocalDocumentProcessor.publish(() -> {
            if (attempts.incrementAndGet() == 1) throw new java.nio.file.AccessDeniedException("busy");
            return Files.move(staged, output, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        }));
        assertEquals(2, attempts.get());
        assertThrows(IOException.class, () -> LocalDocumentProcessor.publish(() -> {
            attempts.incrementAndGet();
            throw new IOException("unrelated");
        }));
        assertEquals(3, attempts.get());
    }

    @Test
    void publishesParseArtifactsWithoutChunks() throws Exception {
        String markdown = "# 设备\r\n\r\n额定值 001.50 bar。\r\n";
        Path input = Files.writeString(root.resolve("input.md"), markdown);
        Path output = processor("copy").parse(input, root.resolve("export"));

        assertEquals(markdown, Files.readString(output.resolve("document.md")));
        assertEquals("001.50", json.readTree(output.resolve("parsed.json").toFile())
                .get("blocks").get(1).get("rawContent").asText().split(" ")[1]);
        assertEquals(markdown, json.readTree(output.resolve("parser-result.json").toFile()).get("markdown").asText());
        assertEquals("REVIEW_REQUIRED", json.readTree(output.resolve("quality-report.json").toFile())
                .get("conclusion").asText());
        assertFalse(Files.exists(output.resolve("chunks.jsonl")));
    }

    @Test
    void freezesChunksAndPublishesCoverageWarningsWithoutOverwritingExports() throws Exception {
        String markdown = "# Spec\n\n001.50 bar\n\n```\nnot a paragraph\n```\n\nSecond paragraph.\n";
        Path input = Files.writeString(root.resolve("input.md"), markdown);
        Path target = root.resolve("export");
        Scope scope = new Scope("test", "docs", "source", 1);
        var processor = processor("copy");
        Path first = processor.process(input, target, scope);
        Path second = processor.process(input, target, scope);
        Path chunksFile = first.resolve("chunks.jsonl");
        List<String> chunks = Files.readAllLines(chunksFile);
        var report = json.readTree(first.resolve("quality-report.json").toFile());

        var ir = json.readTree(first.resolve("parsed.json").toFile());
        assertEquals(2, ir.required("schemaVersion").asInt());
        assertEquals(scope, json.treeToValue(ir.required("scope"), Scope.class));
        var fingerprint = ir.required("parserFingerprint");
        assertEquals(fingerprint, report.required("parserFingerprint"));
        assertEquals(fingerprint, json.readTree(second.resolve("parsed.json").toFile()).required("parserFingerprint"));
        assertNotEquals(fingerprint.asText(), LocalDocumentProcessor.fingerprint(report.required("inputSha256").asText(), "other"));
        assertNotEquals(fingerprint.asText(), LocalDocumentProcessor.fingerprint("f".repeat(64), ir.required("parserProfile").asText()));
        var audit = json.readTree(first.resolve("cleaned.json").toFile());
        assertEquals("clean-v1", audit.required("version").asText());
        assertEquals("001.50 bar", audit.required("blocks").get(1).required("cleanedContent").asText());
        assertNotEquals(first, second);
        assertEquals(chunks, Files.readAllLines(second.resolve("chunks.jsonl")));
        assertEquals(3, chunks.size());
        assertEquals("001.50 bar", json.readTree(chunks.getFirst()).get("text").asText());
        assertEquals("Second paragraph.", json.readTree(chunks.getLast()).get("text").asText());
        assertEquals(3, report.get("chunks").get("count").asInt());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(chunksFile))),
                report.get("chunks").get("sha256").asText());
        assertEquals("CODE", json.readTree(chunks.get(1)).get("kind").asText());
        assertTrue(report.get("warnings").toString().contains("ORIGINAL_PAGE_COVERAGE_UNKNOWN"));
        assertEquals(markdown, Files.readString(input));
    }

    @Test
    void blocksUnsplittableFormulasAndExhaustedHeadingsBeforeApproval() throws Exception {
        var scope = new Scope("test", "docs", "source", 1);
        for (String text : List.of("$$" + "x".repeat(103) + "$$", "# " + "a".repeat(120) + "\n\nbody")) {
            var output = processor("copy").process(Files.writeString(root.resolve("bad.md"), text), root, scope);
            var report = json.readTree(output.resolve("quality-report.json").toFile());
            assertEquals("FAILED", report.required("conclusion").asText());
            assertFalse(FrozenIndexDocument.read(root, output.getFileName().toString(), scope,
                    report.required("inputSha256").asText()).reviewable());
        }
    }

    @Test
    void reportsOversizedIndentationWithoutDroppingOrEmbeddingIt() throws Exception {
        String code = "~~~java\n" + " ".repeat(105) + "value();\n~~~";
        var scope = new Scope("test", "docs", "source", 1);
        var output = processor("copy").process(Files.writeString(root.resolve("deep.md"), code), root, scope);
        var report = json.readTree(output.resolve("quality-report.json").toFile());
        assertTrue(report.required("warnings").toString().contains("WHITESPACE_EXHAUSTS_BUDGET"));
        assertEquals(code, Files.readString(output.resolve("document.md")));
        assertEquals("FAILED", report.required("conclusion").asText());
        assertFalse(FrozenIndexDocument.read(root, output.getFileName().toString(), scope,
                report.required("inputSha256").asText()).reviewable());
    }

    @Test
    void doesNotPublishArtifactsAfterWorkerFailure() throws Exception {
        Path input = Files.writeString(root.resolve("input.md"), "Content.");
        Path target = root.resolve("export");

        assertThrows(IOException.class, () -> processor("failed").parse(input, target));
        assertFalse(Files.exists(target));
    }

    @Test
    void reopensAcceptedSnapshotAndDetectsChangedFrozenArtifacts() throws Exception {
        Path snapshots = root.resolve("snapshots");
        Path input = Files.writeString(root.resolve("input.md"), "Accepted paragraph.");
        var captured = new LocalInputSnapshotStore(snapshots, 4096).capture(input);
        Files.writeString(input, "Changed after acceptance.");
        String reference = snapshots.relativize(captured.path()).toString().replace('\\', '/');
        var restored = FrozenIndexDocument.snapshot(snapshots, reference, captured.originalFileName(),
                captured.sizeBytes(), captured.sha256());
        var scope = new Scope("test", "docs", "source", 7);
        Path artifacts = root.resolve("artifacts");
        Path output = processor("copy").processSnapshot(restored, artifacts, scope);
        String artifactRef = output.getFileName().toString();
        var document = FrozenIndexDocument.read(artifacts, artifactRef, scope, captured.sha256());
        assertEquals("Accepted paragraph.", document.chunks().getFirst().text());
        assertTrue(document.reviewable());

        assertThrows(IOException.class, () -> FrozenIndexDocument.snapshot(snapshots, "../input.md", "input.md",
                captured.sizeBytes(), captured.sha256()));
        assertEquals(document.manifestHash(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(output.resolve("manifest.json")))));
        for (String name : List.of("manifest.json", "document.md", "parser-result.json", "quality-report.json")) {
            Path file = output.resolve(name);
            byte[] bytes = Files.readAllBytes(file);
            Files.writeString(file, " ", java.nio.file.StandardOpenOption.APPEND);
            assertThrows(IOException.class, () -> FrozenIndexDocument.read(artifacts, artifactRef, scope, captured.sha256()));
            Files.write(file, bytes);
        }
        var audit = output.resolve("cleaned.json");
        var before = Files.readAllBytes(audit);
        Files.writeString(audit, "{}");
        assertThrows(IOException.class, () -> FrozenIndexDocument.read(artifacts, artifactRef, scope, captured.sha256()));
        Files.write(audit, before);
        var parsed = output.resolve("parsed.json");
        var original = Files.readAllBytes(parsed);
        Files.writeString(parsed, "{}");
        assertThrows(IOException.class, () -> FrozenIndexDocument.read(artifacts, artifactRef, scope, captured.sha256()));
        Files.write(parsed, original);
        Files.writeString(output.resolve("chunks.jsonl"), "{}\n", java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> FrozenIndexDocument.read(artifacts, artifactRef, scope, captured.sha256()));
    }

    private LocalDocumentProcessor processor(String mode) {
        return new LocalDocumentProcessor(new LocalInputSnapshotStore(root.resolve("snapshots"), 4096),
                ForkedTextParserTest.parser(root.resolve("attempts"), mode, 8192), 100);
    }
}
