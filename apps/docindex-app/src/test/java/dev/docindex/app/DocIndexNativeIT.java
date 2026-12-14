package dev.docindex.app;

import dev.docindex.cli.DocIndexMain;

import dev.docindex.cli.IndexCommands;

import dev.docindex.app.jdbc.*;


import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.core.parser.FrozenIndexDocument;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DocIndexNativeIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path root;

    @Test
    void probesNativeSupportAndRequiresExplicitImageOcr() throws Exception {
        var health = IndexCommands.parserHealth();
        assertTrue(health.ready(), health.error());
        assertEquals(IndexPipeline.fromEnvironment().ocr().languages(), health.ocrLanguages());
        assertEquals("DISABLED", health.minerU());
        var parser = DocIndexMain.processor(root.resolve("snapshots"), root.resolve("attempts"), IndexPipeline.DEFAULT);
        var image = Path.of(getClass().getResource("/fixtures/p0b-ocr-zh.png").toURI());
        var failure = assertThrows(dev.docindex.core.parser.ParserWorkerException.class,
                () -> parser.parse(image, root.resolve("exports")));
        assertTrue(failure.getMessage().contains("OCR_NOT_CONFIGURED"));
        assertFalse(Files.exists(root.resolve("exports")));
    }

    @Test
    void processesTheDocumentWithTheXbergChildJvm() throws Exception {
        Path output = processFixture("p0a-sample.docx");
        String markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.contains("JDocIndex P0A Native Smoke"));
        assertTrue(markdown.contains("原生文档解析验证"));
        assertTrue(Files.readString(output.resolve("chunks.jsonl")).contains("原生文档解析验证"));
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        assertEquals("REVIEW_REQUIRED", report.path("conclusion").asText());
        assertTrue(report.path("pdfPageCoverage").isNull());
        assertTrue(report.path("docxPageHints").isEmpty());
    }

    @Test
    void processesDigitalPdfWithoutLosingNumericPrecision() throws Exception {
        Path output = processFixture("p0b-digital.pdf");
        assertTrue(Files.readString(output.resolve("document.md")).contains("JDocIndex PDF native smoke"));
        assertTrue(Files.readString(output.resolve("chunks.jsonl")).contains("001.50 bar"));
    }

    @Test
    void reportsWordPageHintsFromExplicitAndCachedBreaks() throws Exception {
        Path output = processFixture("p1-word-pagination-hints.docx");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        var raw = JSON.readTree(output.resolve("parser-result.json").toFile());
        var parsed = JSON.readTree(output.resolve("parsed.json").toFile());
        var hints = report.path("docxPageHints");
        var merge = parsed.required("structure").required("wordSource").required("merges").get(0);
        assertEquals("额定压力", merge.required("text").asText());
        assertEquals(2, merge.required("colSpan").asInt());
        assertTrue(report.required("warnings").toString().contains("DOCX_MERGE_REVIEW"));
        assertEquals(3, hints.size());
        assertEquals(hints, raw.path("docxPageHints"));
        assertEquals(hints, parsed.path("docxPageHints"));
        assertTrue(report.path("pdfPageCoverage").isNull());

        var frozen = reopen(output);
        var ranges = frozen.chunks().stream().flatMap(chunk -> chunk.sourceRanges().stream()).toList();
        assertTrue(frozen.reviewable());
        assertTrue(ranges.stream().allMatch(range -> range.pdfPage() == null));
        assertEquals(List.of(1, 2, 3), ranges.stream().map(range -> range.docxPageHint()).distinct().toList());
        String markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.substring(hints.path(2).path("markdownStart").asInt(),
                hints.path(2).path("markdownEnd").asInt()).contains("第三页提示"));
        assertTrue(markdown.contains("001.50"));
    }

    @Test
    void mapsUtf8PageBoundariesToFrozenUtf16SourceRanges() throws Exception {
        Path output = processFixture("p1-pdf-pages.pdf");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        var coverage = report.path("pdfPageCoverage");
        var parsed = JSON.readTree(output.resolve("parsed.json").toFile());
        var raw = JSON.readTree(output.resolve("parser-result.json").toFile());
        assertEquals(2, coverage.path("expectedPages").asInt());
        assertEquals(coverage, parsed.path("pdfPageCoverage"));
        assertEquals(coverage, raw.path("pdfPageCoverage"));
        assertTrue(report.path("warnings").toString().contains("PARSER_REPORTED_WARNINGS"));
        var diagnostics = report.path("diagnostics");
        assertTrue(diagnostics.path("warnings").valueStream().anyMatch(warning -> warning.path("source").asText()
                .equals("ocr") && warning.path("impact").asText().equals("REVIEW")));
        assertEquals(diagnostics, raw.path("diagnostics"));
        assertEquals(diagnostics, parsed.path("diagnostics"));

        var frozen = reopen(output);
        assertTrue(frozen.reviewable());
        var ranges = frozen.chunks().stream().flatMap(chunk -> chunk.sourceRanges().stream()).toList();
        assertEquals(List.of(1, 2), ranges.stream().map(range -> range.pdfPage()).toList());
        String markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.substring(ranges.getFirst().markdownStart(), ranges.getFirst().markdownEnd())
                .endsWith("Café"));
        assertTrue(markdown.substring(ranges.getLast().markdownStart(), ranges.getLast().markdownEnd())
                .endsWith("Résumé"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_OCR_TESSDATA_DIR", matches = ".+")
    void retainsTheUnitOnAnInclinedScan() throws Exception {
        var output = processFixture("p4-skew.pdf");
        var markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.contains("Tilted gauge 93 psi"), markdown);
        assertTrue(reopen(output).chunks().stream().anyMatch(chunk -> chunk.text().contains("93 psi")
                && chunk.sourceRanges().stream().anyMatch(range -> Integer.valueOf(1).equals(range.pdfPage()))));
    }

    @Test
    void appliesVerifiedColumnsWithoutChangingTheNativeDocument() throws Exception {
        var output = processFixture("p4-columns.pdf");
        var nativeText = JSON.readTree(output.resolve("native-result.json").toFile()).required("content").asText();
        var markdown = Files.readString(output.resolve("document.md"));
        assertTrue(nativeText.indexOf("Beta turbine") < nativeText.indexOf("Fuel capacity"));
        if (java.util.ServiceLoader.load(dev.docindex.api.PdfBlankPageVerifier.class).findFirst().isPresent()) {
            assertTrue(markdown.indexOf("Fuel capacity") < markdown.indexOf("Beta turbine"), markdown);
            assertEquals(nativeText.length(), markdown.length());
        } else {
            assertEquals(nativeText, markdown);
        }
        assertTrue(reopen(output).chunks().stream().flatMap(c -> c.sourceRanges().stream())
                .allMatch(range -> Integer.valueOf(1).equals(range.pdfPage())));
    }

    @Test
    void preservesPdfFormulaWhenOcrIsConfigured() throws Exception {
        var output = processFixture("p4-formula.pdf");
        String markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.contains("V = I x R"), markdown);
        assertTrue(markdown.contains("18 V"), markdown);
    }

    @Test
    void retainsStructuredParsingFallbackButBlocksApproval() throws Exception {
        Path input = Files.writeString(root.resolve("incomplete.json"), "{\"retained\":\"001.50 bar\",\"missing\":");
        Path output = process(input);
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        var warning = report.path("diagnostics").path("warnings").get(0);
        assertEquals("parse-fallback", warning.path("source").asText());
        assertEquals("INCOMPLETE_CONTENT", warning.path("impact").asText());
        assertTrue(report.path("warnings").toString().contains("PARSER_CONTENT_INCOMPLETE"));
        assertTrue(Files.readString(output.resolve("document.md")).contains("001.50 bar"));
        assertFalse(reopen(output).reviewable());
    }

    @Test
    void blocksApprovalForAnUnextractedPdfPageWithoutRenumberingLaterPages() throws Exception {
        Path output = processFixture("p1-pdf-page-without-text.pdf");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        var coverage = report.path("pdfPageCoverage");
        assertEquals(3, coverage.path("expectedPages").asInt());
        var unextractedPage = coverage.path("pages").path(1);
        assertEquals(2, unextractedPage.path("number").asInt());
        assertTrue(List.of("EMPTY_OR_UNEXTRACTED", "OCR_FAILED").contains(unextractedPage.path("state").asText()));
        assertTrue(unextractedPage.path("markdownRange").isNull());
        if (System.getenv("DOCINDEX_OCR_TESSDATA_DIR") != null
                && java.util.ServiceLoader.load(dev.docindex.api.PdfBlankPageVerifier.class).findFirst().isPresent()) {
            assertTrue(report.path("diagnostics").toString().contains("Page 2 OCR unresolved"));
        }
        assertTrue(report.path("warnings").toString().contains("PDF_PAGE_COVERAGE_INCOMPLETE"));
        var frozen = reopen(output);
        assertFalse(frozen.reviewable());
        var pages = frozen.chunks().stream().flatMap(chunk -> chunk.sourceRanges().stream())
                .map(range -> range.pdfPage()).toList();
        assertEquals(List.of(1, 3), pages);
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

    @Test
    void keepsSlideNumbersVisibilityAndNotesSeparateFromIndexedBody() throws Exception {
        Path output = processFixture("p1-slides-ordered.pptx");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        var coverage = report.required("pptxSlideCoverage");
        assertEquals(3, coverage.required("expectedSlides").asInt());
        assertTrue(coverage.required("sourceOrderVerified").asBoolean());
        var slides = coverage.required("slides");
        assertFalse(slides.get(0).required("hidden").asBoolean());
        assertTrue(slides.get(1).required("hidden").asBoolean());
        assertTrue(slides.get(2).required("hasSpeakerNotes").asBoolean());
        assertFalse(report.toString().contains("NOTE-792"));
        var raw = JSON.readTree(output.resolve("parser-result.json").toFile()).required("pptxSlideCoverage");
        var parsed = JSON.readTree(output.resolve("parsed.json").toFile()).required("pptxSlideCoverage");
        assertEquals(raw, parsed);
        assertTrue(raw.required("slides").get(2).required("speakerNotes").asText().contains("NOTE-792"));
        var markdown = Files.readString(output.resolve("document.md"));
        assertFalse(markdown.contains("NOTE-792"));
        assertFalse(Files.readString(output.resolve("chunks.jsonl")).contains("NOTE-792"));
        var frozen = reopen(output);
        assertTrue(frozen.reviewable(), report.toString());
        assertEquals(3, frozen.chunks().size());
        var bodies = List.of("001.50 bar", "12.75%", "Résumé");
        for (int i = 0; i < bodies.size(); i++) {
            var chunk = frozen.chunks().get(i);
            var range = chunk.sourceRanges().getFirst();
            assertEquals(i + 1, range.pptxSlide());
            assertTrue(markdown.substring(range.markdownStart(), range.markdownEnd()).contains(bodies.get(i)));
            assertEquals(List.of(i + 1), chunk.sourceRanges().stream().map(r -> r.pptxSlide()).distinct().toList());
        }
    }

    @Test
    void retainsSlideAfterAnEmptySlideWithoutInventingText() throws Exception {
        Path output = processFixture("p1-slides-empty-middle.pptx");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        var slides = report.required("pptxSlideCoverage").required("slides");
        assertEquals(2, slides.get(1).required("number").asInt());
        assertTrue(slides.get(1).required("body").isNull());
        assertTrue(slides.get(1).required("emptyBodyConfirmed").asBoolean());
        var frozen = reopen(output);
        assertTrue(frozen.reviewable());
        assertEquals(List.of(1, 3), frozen.chunks().stream().flatMap(c -> c.sourceRanges().stream())
                .map(r -> r.pptxSlide()).distinct().toList());
    }

    @Test
    void blocksGraphicOnlySlideAndKeepsTheFollowingSlideNumber() throws Exception {
        Path output = processFixture("p1-slides-graphic.pptx");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        var slides = report.required("pptxSlideCoverage").required("slides");
        assertFalse(slides.get(1).required("emptyBodyConfirmed").asBoolean());
        assertTrue(report.required("warnings").toString().contains("PPTX_SLIDE_COVERAGE_INCOMPLETE"));
        var frozen = reopen(output);
        assertFalse(frozen.reviewable());
        assertEquals(List.of(1, 3), frozen.chunks().stream().flatMap(c -> c.sourceRanges().stream())
                .map(r -> r.pptxSlide()).distinct().toList());
    }

    @Test
    void indexesSlidesInPlaybackOrderAndPreservesTheNativeArtifact() throws Exception {
        Path output = processFixture("p1-slides-reordered.pptx");
        var raw = JSON.readTree(output.resolve("parser-result.json").toFile());
        var nativeSlides = raw.required("pptxSlideCoverage").required("slides");
        assertEquals(List.of(2, 3, 1), nativeSlides.valueStream().map(s -> s.required("number").asInt()).toList());
        assertTrue(raw.required("markdown").asText().startsWith("## 规格"));

        var parsed = JSON.readTree(output.resolve("parsed.json").toFile()).required("pptxSlideCoverage");
        var slides = parsed.required("slides");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile()).required("pptxSlideCoverage");
        assertTrue(report.required("sourceOrderVerified").asBoolean());
        assertTrue(report.required("slides").get(2).required("hidden").asBoolean());
        assertTrue(slides.get(0).required("speakerNotes").asText().contains("NOTE-792"));
        String markdown = Files.readString(output.resolve("document.md"));
        assertTrue(markdown.startsWith("## 验收 😀"));
        assertFalse(markdown.contains("NOTE-792"));
        var frozen = reopen(output);
        assertTrue(frozen.reviewable());
        var evidence = List.of("Résumé", "001.50 bar", "12.75%");
        assertEquals(evidence.size(), frozen.chunks().size());
        for (int i = 0; i < evidence.size(); i++) {
            var chunk = frozen.chunks().get(i);
            assertEquals(i + 1, slides.get(i).required("number").asInt());
            assertEquals(i + 1, chunk.sourceRanges().getFirst().pptxSlide());
            var range = chunk.sourceRanges().getFirst();
            assertEquals(chunk.text(), markdown.substring(range.markdownStart(), range.markdownEnd()));
            assertTrue(chunk.text().contains(evidence.get(i)));
            assertFalse(chunk.embeddingInput().contains("NOTE-792"));
        }
    }

    @Test
    void blocksApprovalWhenMultipleSourceSlidesReferToTheSamePart() throws Exception {
        Path output = processFixture("p1-slides-ambiguous-target.pptx");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        assertFalse(report.required("pptxSlideCoverage").required("sourceOrderVerified").asBoolean());
        assertTrue(report.required("warnings").toString().contains("PPTX_SOURCE_ORDER_UNVERIFIED"));
        var frozen = reopen(output);
        assertFalse(frozen.reviewable());
        assertTrue(frozen.chunks().stream().flatMap(c -> c.sourceRanges().stream()).allMatch(r -> r.pptxSlide() == null));
    }

    @Test
    void acceptsAConfirmedEmptyWorksheetWithoutDroppingLaterHiddenSheetText() throws Exception {
        Path output = processFixture("p1-sheets-empty.xlsx");
        var frozen = reopen(output);
        assertTrue(frozen.reviewable());
        var sheets = JSON.readTree(output.resolve("quality-report.json").toFile()).required("xlsxSheets");
        assertEquals(3, sheets.size());
        if ("true".equals(System.getenv("DOCINDEX_XLSX_CELLS"))) {
            var ir = JSON.readTree(output.resolve("parsed.json").toFile()).required("xlsxSheets");
            var evidence = ir.get(0).required("evidence");
            assertTrue(sheets.get(0).required("cellRangesVerified").asBoolean());
            assertEquals("D4", evidence.required("cells").get(0).required("address").asText());
            assertEquals("001.50 bar", evidence.required("cells").get(3).required("display").asText());
            assertEquals("D4:E5", frozen.chunks().getFirst().sourceRanges().getFirst().xlsxCellRange());
            assertEquals("A1:B2", frozen.chunks().getLast().sourceRanges().getFirst().xlsxCellRange());
            assertTrue(ir.get(1).required("evidence").required("cells").isEmpty());
        } else {
            assertTrue(sheets.get(0).required("cellProvider").isNull());
            assertTrue(frozen.chunks().stream().flatMap(c -> c.sourceRanges().stream())
                    .allMatch(r -> r.xlsxCellRange() == null));
        }
        assertTrue(sheets.get(1).required("empty").asBoolean());
        assertTrue(sheets.get(1).required("body").isNull());
        var refs = frozen.chunks().stream().flatMap(chunk -> chunk.sourceRanges().stream())
                .map(range -> range.xlsxSheet()).distinct().toList();
        assertEquals(List.of(1, 3), refs.stream().map(ref -> ref.position()).toList());
        for (var chunk : frozen.chunks()) {
            var range = chunk.sourceRanges().getFirst();
            assertEquals(1, range.xlsxTableRows().firstRow());
            assertEquals(2, range.xlsxTableRows().lastRow());
        }
        assertEquals(2, sheets.get(0).required("verifiedTableRows").asInt());
        assertEquals(2, sheets.get(0).required("verifiedTableColumns").asInt());
        assertEquals(List.of("指标 😀", "审计"), refs.stream().map(ref -> ref.name()).toList());
        assertEquals(List.of("VISIBLE", "HIDDEN"), refs.stream().map(ref -> ref.visibility().name()).toList());
        var texts = frozen.chunks().stream().map(chunk -> chunk.text()).toList();
        assertTrue(texts.stream().anyMatch(text -> text.contains("001.50 bar")));
        assertTrue(texts.stream().anyMatch(text -> text.contains("002.70")));
    }

    @Test
    void blocksAnUncachedFormulaSheetThatTheNativeParserTreatsAsEmpty() throws Exception {
        Path output = processFixture("p1-sheets-formula-only.xlsx");
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        var warning = report.required("diagnostics").required("warnings").valueStream()
                .filter(w -> "xlsx-sheet-coverage".equals(w.required("source").asText())).findFirst().orElseThrow();
        assertEquals("INCOMPLETE_CONTENT", warning.required("impact").asText());
        assertTrue(warning.required("message").asText().contains("公式专页"));
        assertTrue(report.required("warnings").toString().contains("PARSER_CONTENT_INCOMPLETE"));
        assertFalse(reopen(output).reviewable());
    }

    @Test
    void checksFormulaCachesEvenWhenTheRestOfTheWorksheetParses() throws Exception {
        var good = processFixture("p1-sheets-mixed-formula-cached.xlsx");
        assertTrue(reopen(good).reviewable());
        String markdown = Files.readString(good.resolve("document.md"));
        assertTrue(markdown.contains("27.5"));
        if ("true".equals(System.getenv("DOCINDEX_XLSX_CELLS"))) {
            var cell = JSON.readTree(good.resolve("parsed.json").toFile()).required("xlsxSheets").get(0)
                    .required("evidence").required("cells").get(3);
            assertEquals("B2", cell.required("address").asText());
            assertEquals("25*1.1", cell.required("formula").asText());
            assertEquals("27.5", cell.required("cachedValue").asText());
            assertEquals("NUMERIC", cell.required("cachedType").asText());
        }
        assertTrue(markdown.contains("001.50"));
        for (String kind : List.of("uncached", "error")) {
            var output = processFixture("p1-sheets-mixed-formula-" + kind + ".xlsx");
            var report = JSON.readTree(output.resolve("quality-report.json").toFile());
            var warning = report.required("diagnostics").required("warnings").valueStream()
                    .filter(w -> "xlsx-sheet-coverage".equals(w.required("source").asText())).findFirst().orElseThrow();
            assertEquals("INCOMPLETE_CONTENT", warning.required("impact").asText());
            String reason = "error".equals(kind) ? "has a cached Excel error" : "has no cached result";
            assertEquals("Worksheet 1 '预算': formula cell B2 " + reason, warning.required("message").asText());
            assertTrue(Files.readString(output.resolve("document.md")).contains("001.50"));
            assertFalse(reopen(output).reviewable());
        }
    }

    @Test
    void repeatsVerifiedHeadersAndIndexesConsecutiveGroupsOfWholeRows() throws Exception {
        var output = processFixture("p1-sheets-long-table.xlsx");
        var doc = reopen(output);
        assertTrue(doc.reviewable());
        assertTrue(doc.chunks().size() > 1);
        String markdown = Files.readString(output.resolve("document.md"));
        int next = 2;
        for (var chunk : doc.chunks()) {
            assertTrue(chunk.embeddingInput().codePointCount(0, chunk.embeddingInput().length()) <= 2048);
            assertEquals(2, chunk.sourceRanges().size());
            var header = chunk.sourceRanges().getFirst();
            var data = chunk.sourceRanges().getLast();
            assertEquals(1, header.xlsxTableRows().firstRow());
            assertEquals(1, header.xlsxTableRows().lastRow());
            assertEquals(next, data.xlsxTableRows().firstRow());
            if ("true".equals(System.getenv("DOCINDEX_XLSX_CELLS"))) {
                assertEquals("A1:C1", header.xlsxCellRange());
                assertEquals("A" + next + ":C" + data.xlsxTableRows().lastRow(), data.xlsxCellRange());
            }
            String heading = markdown.substring(header.markdownStart(), header.markdownEnd());
            assertTrue(heading.contains("压力 (bar)"));
            String body = markdown.substring(data.markdownStart(), data.markdownEnd());
            assertEquals(heading + "\n" + body, chunk.text());
            for (String line : body.lines().toList()) {
                assertTrue(line.startsWith("| ROW-%03d | %03d.50 |".formatted(next - 1, next - 1)));
                assertTrue(line.endsWith("完 |"));
                next++;
            }
            assertEquals(next - 1, data.xlsxTableRows().lastRow());
        }
        assertEquals(47, next);
    }

    @Test
    void retainsHtmlTreeMergedCellsAndIndependentTableView() throws Exception {
        Path html = Files.writeString(root.resolve("grid.html"), """
                <html><head><meta charset="utf-8"><title>报告</title></head>
                <body><h1>仪表</h1><p>核对原始读数。</p>
                <table><tr><th colspan="2">压力</th></tr>
                <tr><td rowspan="2">001.50</td><td>bar</td></tr>
                <tr><td>备用</td></tr></table></body></html>
                """);
        var output = process(html);
        var tree = JSON.readTree(output.resolve("parsed.json").toFile()).required("structure");
        assertEquals("text/html", tree.required("mimeType").asText());
        assertEquals(1, tree.required("tables").size());
        var nodes = tree.required("nodes");
        var grid = nodes.valueStream().filter(n -> n.required("type").asText().equals("Table"))
                .findFirst().orElseThrow().required("grid");
        assertEquals(3, grid.required("rows").asInt());
        assertEquals(2, grid.required("columns").asInt());
        var cells = grid.required("cells");
        assertTrue(cells.get(0).required("header").asBoolean());
        assertEquals(2, cells.get(0).required("colSpan").asInt());
        assertEquals(2, cells.get(1).required("rowSpan").asInt());
        assertEquals("001.50", cells.get(1).required("content").asText());
        assertTrue(nodes.valueStream().anyMatch(n -> n.required("parent").isInt()));
        assertEquals(tree, JSON.readTree(output.resolve("parser-result.json").toFile()).required("structure"));
        assertTrue(reopen(output).reviewable());
    }

    @Test
    void preservesMarkdownFormulasAndPlainTextAndCsvValues() throws Exception {
        Path md = process(Files.writeString(root.resolve("formula.md"), "# 公式\n\n$$x^2+y^2$$\n\n验证 12.75%"));
        var tree = JSON.readTree(md.resolve("parsed.json").toFile()).required("structure");
        assertEquals("x^2+y^2", tree.required("formulas").get(0).required("latex").asText());
        assertTrue(tree.required("nodes").valueStream().anyMatch(n -> "Formula".equals(n.path("type").asText())));
        assertTrue(reopen(md).reviewable());
        Path txt = process(Files.writeString(root.resolve("values.txt"), "温度记录 -003.50 °C\n"));
        assertTrue(Files.readString(txt.resolve("document.md")).contains("-003.50 °C"));
        assertTrue(reopen(txt).reviewable());
        Path csv = process(Files.writeString(root.resolve("readings.csv"),
                "编号,说明,结果\r\n0007,\"第一行\n第二行\",001.50 bar\r\n0008,备用,12.75%\r\n"));
        String text = Files.readString(csv.resolve("document.md"));
        for (String expected : List.of("0007", "第一行", "第二行", "001.50 bar", "12.75%")) {
            assertTrue(text.contains(expected), text);
        }
        assertTrue(reopen(csv).reviewable());
    }

    @Test
    void bindsImageBytesToTheirSourceNodeAndRejectsChangesAfterExport() throws Exception {
        var output = processFixture("p1-word-image.docx");
        var assets = JSON.readTree(output.resolve("assets.json").toFile());
        var nativeResult = JSON.readTree(output.resolve("native-result.json").toFile());
        assertEquals(1, nativeResult.required("images").size());
        var tree = JSON.readTree(output.resolve("parsed.json").toFile()).required("structure");
        assertEquals(assets, tree.required("resources"));
        var image = assets.required("images").get(0);
        assertEquals("image/png", image.required("mediaType").asText());
        var node = tree.required("nodes").valueStream().filter(n -> "Image".equals(n.path("type").asText()))
                .findFirst().orElseThrow();
        assertEquals(node.required("id"), image.required("nodeIds").get(0));
        assertTrue(reopen(output).reviewable());
        var path = output.resolve(image.required("file").required("name").asText());
        var bytes = Files.readAllBytes(path);
        bytes[0] ^= 1;
        Files.write(path, bytes);
        assertThrows(IOException.class, () -> reopen(output));
        Files.delete(path);
        assertThrows(IOException.class, () -> reopen(output));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_OCR_TESSDATA_DIR", matches = ".+")
    void verifiesJpegScanMixedAndBlankPagesUsingLocalOcr() throws Exception {
        for (String file : List.of("p1-ocr-zh.jpg", "p1-pdf-scan.pdf", "p1-pdf-mixed.pdf", "p1-pdf-blank.pdf")) {
            var output = processFixture(file);
            var markdown = Files.readString(output.resolve("document.md"));
            assertTrue(markdown.contains("001.50 bar"), file + " " + markdown);
            var doc = reopen(output);
            if (file.endsWith(".jpg")) {
                assertTrue(doc.reviewable());
                assertTrue(doc.chunks().stream().flatMap(c -> c.sourceRanges().stream())
                        .allMatch(range -> range.pdfPage() == null));
                continue;
            }
            int last = file.contains("blank") ? 3 : file.contains("mixed") ? 2 : 1;
            var pages = JSON.readTree(output.resolve("quality-report.json").toFile())
                    .required("pdfPageCoverage").required("pages");
            assertEquals(last, pages.size());
            assertEquals("PROCESSED_NONEMPTY", pages.get(last - 1).path("state").asText());
            assertTrue(doc.chunks().stream().flatMap(c -> c.sourceRanges().stream())
                    .anyMatch(r -> Integer.valueOf(last).equals(r.pdfPage())
                            && markdown.substring(r.markdownStart(), r.markdownEnd()).contains("001.50 bar")), file);
            if (last > 1) {
                assertTrue(markdown.contains("003.50 bar"));
            }
            if (last == 3) {
                boolean verified = java.util.ServiceLoader.load(dev.docindex.api.PdfBlankPageVerifier.class)
                        .findFirst().isPresent();
                assertEquals(verified ? "PROCESSED_EMPTY_CONFIRMED" : "EMPTY_OR_UNEXTRACTED",
                        pages.get(1).path("state").asText());
                assertEquals(verified, doc.reviewable());
            } else {
                assertTrue(doc.reviewable(), file);
            }
        }
    }

    private FrozenIndexDocument.Prepared reopen(Path output) throws IOException {
        var report = JSON.readTree(output.resolve("quality-report.json").toFile());
        return FrozenIndexDocument.read(output.getParent(), output.getFileName().toString(),
                JSON.treeToValue(report.path("chunks").path("scope"), Scope.class),
                report.path("inputSha256").asText());
    }

    private Path processFixture(String name) throws Exception {
        Path input = root.resolve(name);
        try (var sample = getClass().getResourceAsStream("/fixtures/" + name)) {
            if (sample == null) {
                throw new IOException("Missing standalone smoke fixture: " + name);
            }
            Files.copy(sample, input);
        }
        return process(input);
    }

    private Path process(Path input) throws Exception {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.exists(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        String classPath = Arrays.stream(System.getProperty("surefire.test.class.path",
                        System.getProperty("java.class.path")).split(Pattern.quote(File.pathSeparator)))
                .map(path -> Path.of(path).toAbsolutePath().toString()).collect(Collectors.joining(File.pathSeparator));
        var execution = new ParserProcessRunner().run(List.of(java.toString(), "-cp", classPath,
                        DocIndexMain.class.getName(), "process", input.toString(), "--out", root.resolve("out").toString()),
                root, Duration.ofMinutes(3), 8192);
        assertEquals(0, execution.exitCode(), execution.stderr().text());
        return Path.of(execution.stdout().text().trim());
    }
}
