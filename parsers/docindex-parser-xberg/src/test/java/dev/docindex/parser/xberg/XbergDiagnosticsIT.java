package dev.docindex.parser.xberg;

import dev.docindex.api.ParserDiagnostics.Impact;
import io.xberg.ExtractInput;
import io.xberg.ExtractInputKind;
import io.xberg.ExtractedDocument;
import io.xberg.ExtractionConfig;
import io.xberg.OcrPageFailure;
import io.xberg.ProcessingWarning;
import io.xberg.SecurityLimits;
import io.xberg.Xberg;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class XbergDiagnosticsIT {
    @Test
    void classifiesActualNativeFallbackAndTruncation(@TempDir Path root) throws Exception {
        Path path = Files.writeString(root.resolve("incomplete.json"),
                "{\"value\":\"" + "x".repeat(80) + "\",\"missing\":");
        var input = ExtractInput.builder().withKind(ExtractInputKind.URI).withUri(path.toString()).build();
        var config = ExtractionConfig.builder().withDisableOcr(true)
                .withSecurityLimits(SecurityLimits.builder().withMaxContentSize(64L).build()).build();
        var diagnostics = XbergDiagnostics.map(Xberg.extract(input, config).results().getFirst());

        assertEquals(2, diagnostics.warningCount());
        assertEquals(List.of(Impact.INCOMPLETE_CONTENT, Impact.TRUNCATED_CONTENT),
                diagnostics.warnings().stream().map(warning -> warning.impact()).toList());
    }

    @Test
    void standaloneMarkdownReportsAnOmittedWorksheet() throws Exception {
        var extractor = new XbergTextExtractor();
        Path valid = Path.of(getClass().getResource("/fixtures/p1-sheets-empty.xlsx").toURI());
        assertTrue(extractor.extractMarkdown(valid).contains("002.70"));
        Path incomplete = Path.of(getClass().getResource("/fixtures/p1-sheets-formula-only.xlsx").toURI());
        assertTrue(assertThrows(IOException.class, () -> extractor.extractMarkdown(incomplete))
                .getMessage().contains("公式专页"));
    }

    @Test
    void boundsWarningDetailsWithoutLosingCountsOrFailedPageIdentity() {
        String detail = "x".repeat(511) + "😀";
        var document = ExtractedDocument.builder()
                .withProcessingWarnings(Collections.nCopies(65, new ProcessingWarning("ocr", detail)))
                .withOcrPageFailures(List.of(new OcrPageFailure(2, detail, true))).build();
        var diagnostics = XbergDiagnostics.map(document);

        assertEquals(65, diagnostics.warningCount());
        assertEquals(64, diagnostics.warnings().size());
        assertTrue(diagnostics.warnings().getFirst().shortened());
        assertEquals("x".repeat(511), diagnostics.warnings().getFirst().message());
        var failure = diagnostics.ocrFailures().getFirst();
        assertEquals(2, failure.page());
        assertTrue(failure.recovered());
        assertTrue(failure.shortened());
        assertEquals("x".repeat(511), failure.error());
    }
}
