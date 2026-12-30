package dev.docindex.core.parser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StructuredTextTest {
    private static final String PROFILE = "test-text-structured-v1";
    private static final String HEADER = "| 行号 | 分组 | 每床标牌数（枚） | 备注 |\n| --- | --- | --- | --- |";
    private final Scope scope = new Scope("offline", "structured", "synthetic", 3);
    private final ObjectMapper json = new ObjectMapper();
    @TempDir Path root;

    private LocalDocumentProcessor processor(String profile, int limit) {
        var store = new LocalInputSnapshotStore(root.resolve("snapshots"), 2 << 20);
        var parser = new ForkedTextParser(List.of("unused"), root.resolve("attempts"), Duration.ofSeconds(5),
                65536, 16 << 20, profile.equals("legacy"));
        return new LocalDocumentProcessor(store, parser, limit, profile);
    }

    private JsonNode report(Path dir) throws IOException {
        return json.readTree(dir.resolve("quality-report.json").toFile());
    }

    private FrozenIndexDocument.Prepared read(Path dir) throws IOException {
        return FrozenIndexDocument.read(root, dir.getFileName().toString(), scope, report(dir).path("inputSha256").asText());
    }

    @Test void independentParagraphsKeepUtf16OffsetsAndOldGrouping() throws Exception {
        String text = "# 观察 🌱\r\n先登记堵点位置。\r\n雨后床边通道积水时暂停巡床。";
        Path input = Files.writeString(root.resolve("original.txt"), text);
        Path old = processor("legacy", 120).process(input, root, scope);
        assertFalse(report(old).has("evidence"));
        assertEquals(1, read(old).chunks().size());
        Path dir = processor(PROFILE, 120).process(input, root, scope);
        assertNotEquals(report(old).get("parserFingerprint"), report(dir).get("parserFingerprint"));
        assertEquals("structured-v1", report(dir).path("evidence").path("profile").asText());
        assertEquals("[\"headingPath\",\"text\"]", report(dir).path("evidence").path("embeddingFields").toString());
        assertFalse(report(dir).toString().contains("original.txt"));
        assertTrue(report(dir).path("evidence").path("issues").isEmpty());
        var chunks = read(dir).chunks();
        assertEquals(2, chunks.size());
        assertNotEquals(chunks.getFirst().id(), chunks.getLast().id());
        for (var chunk : chunks) {
            assertEquals(List.of("观察 🌱"), chunk.headingPath());
            var range = chunk.sourceRanges().getFirst();
            assertEquals(chunk.text(), text.substring(range.markdownStart(), range.markdownEnd()));
            assertNull(range.pdfPage());
            assertNull(range.docxPageHint());
        }
        assertEquals(1, read(old).chunks().size());
        assertEquals(ChunkManifest.hashFile(dir.resolve("document.md")),
                report(dir).path("evidence").path("documentSha256").asText());
        Files.writeString(dir.resolve("document.md"), "changed");
        assertTrue(assertThrows(IOException.class, () -> read(dir)).getMessage().contains("text evidence"));
    }

    @Test void repeatedHeadingAndUnitAreReturnedEvenForTheLastGroup() throws Exception {
        var body = new StringBuilder("【第1页】育苗表甲\n").append(HEADER).append('\n');
        for (int i = 1; i <= 32; i++) {
            body.append("| ").append(i).append(" | 试验组 | 1 | 仅限本组当班复查，不得跨组抄录 |\n");
        }
        String tail = "| 33 | 青竹组 | 5 | 末行复核 |";
        String text = body + "【第2页】育苗表甲（续）\n" + HEADER + "\n" + tail;
        assertTrue(text.indexOf(tail) > 900);
        var input = Files.writeString(root.resolve("table.txt"), text);
        var processor = processor(PROFILE, 200);
        var first = processor.process(input, root, scope);
        var second = processor.process(input, root, scope);
        var frozen = read(first);
        assertEquals(frozen.chunks(), read(second).chunks());
        assertEquals("REVIEW_REQUIRED", frozen.conclusion());
        assertEquals(text, Files.readString(first.resolve("document.md")));
        var tables = frozen.chunks().stream().filter(c -> c.kind().name().equals("TABLE")).toList();
        assertTrue(tables.size() > 2);
        int next = 2;
        String id = tables.getFirst().sourceRanges().getFirst().tableSlice().tableId();
        for (var chunk : tables) {
            assertTrue(chunk.text().startsWith(HEADER + "\n"));
            assertTrue(chunk.embeddingInput().contains("每床标牌数（枚）"));
            var ranges = chunk.sourceRanges();
            for (var range : ranges) {
                assertNull(range.pdfPage());
                assertNotNull(range.tableSlice());
                assertTrue(chunk.text().contains(text.substring(range.markdownStart(), range.markdownEnd())));
            }
            var rows = ranges.getLast().tableSlice();
            if (rows.tableId().equals(id)) {
                assertEquals(next, rows.firstRow());
                next = rows.lastRow() + 1;
            }
        }
        assertEquals(34, next);
        assertEquals(HEADER + "\n" + tail, tables.getLast().text());
        assertNotEquals(id, tables.getLast().sourceRanges().getLast().tableSlice().tableId());
        var manifest = json.readTree(first.resolve("manifest.json").toFile());
        assertEquals(frozen.qualityHash(), manifest.path("artifacts").path("quality-report.json").asText());
        assertEquals(tables.getLast().embeddingInputSha256(),
                manifest.path("chunks").get(tables.getLast().ordinal()).path("embeddingInputSha256").asText());
        var file = first.resolve("quality-report.json");
        Files.writeString(file, Files.readString(file).replace("structured-v1", "structured-v2"));
        assertThrows(IOException.class, () -> read(first));
    }

    @Test void markdownSoftWrapsAndFencedExamplesStayTogether() throws Exception {
        String source = "# 记录\n\n第一段\n折行仍是第一段。\n\n第二段。\n\n" + HEADER
                + "\n| 1 | 甲 | 4 | 仅限甲组 |\n\n" + "~~~\n| 孤立的示例 |\n~~~";
        var input = Files.writeString(root.resolve("record.md"), source);
        var dir = processor(PROFILE, 180).process(input, root, scope);
        var chunks = read(dir).chunks();
        assertEquals(4, chunks.size());
        assertEquals("第一段\n折行仍是第一段。", chunks.getFirst().text());
        assertEquals("第二段。", chunks.get(1).text());
        assertEquals("TABLE", chunks.get(2).kind().name());
        assertEquals("CODE", chunks.getLast().kind().name());
        assertEquals(List.of("记录"), chunks.get(2).headingPath());
        assertEquals("REVIEW_REQUIRED", read(dir).conclusion());
    }

    @Test void ambiguousTablesAndUnsupportedInputsNeverUseAnUnverifiedFallback() throws Exception {
        for (var file : List.of("| 项目 | 标识 |\n| 甲 | 乙 |", HEADER, HEADER + "\n| 1 | 甲 | 1 | 一 |\n" + HEADER)) {
            var input = Files.writeString(root.resolve("ambiguous.md"), file);
            var dir = processor(PROFILE, 180).process(input, root, scope);
            assertFalse(read(dir).reviewable());
            assertFalse(report(dir).path("evidence").path("issues").isEmpty());
            assertEquals(file, Files.readString(dir.resolve("document.md")));
        }
        var invalid = Files.write(root.resolve("binary.txt"), new byte[]{1, 0, -1});
        assertThrows(IOException.class, () -> processor(PROFILE, 180).process(invalid, root, scope));
        var large = Files.writeString(root.resolve("oversize.txt"), "a".repeat(1048577));
        assertThrows(IOException.class, () -> processor(PROFILE, 180).process(large, root, scope));
    }

    @Test void malformedAndOverBudgetRowsRemainReadableButCannotPublish() throws Exception {
        for (var row : List.of("| 1 | 错列 | 2 |", "| 1 | " + "长".repeat(120) + " | 4 | 备注 |")) {
            var text = "## 表一\n正文。\n" + HEADER + "\n" + row;
            var input = Files.writeString(root.resolve("invalid.md"), text);
            var result = processor(PROFILE, 90).process(input, root, scope);
            var issue = report(result).path("evidence").path("issues").get(0);
            assertEquals(row.length() > 90 ? "TABLE_ROW_OVER_BUDGET" : "TABLE_COLUMN_MISMATCH", issue.path("code").asText());
            assertEquals(row, text.substring(issue.get("markdownStart").asInt(), issue.get("markdownEnd").asInt()));
            assertEquals(text, Files.readString(result.resolve("document.md")));
            assertEquals("FAILED", read(result).conclusion());
            assertFalse(read(result).reviewable());
        }
    }
}
