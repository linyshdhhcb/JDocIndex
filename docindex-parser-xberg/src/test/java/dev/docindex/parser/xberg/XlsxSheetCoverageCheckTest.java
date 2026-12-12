package dev.docindex.parser.xberg;

import io.xberg.ExtractedDocument;
import io.xberg.PageContent;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class XlsxSheetCoverageCheckTest {
    @Test
    void reportsTheHiddenSheetWhenItsNonemptyBodyIsMissingFromCombinedMarkdown() throws Exception {
        var source = Path.of(getClass().getResource("/fixtures/p1-sheets-empty.xlsx").toURI());
        var pages = List.of(
                PageContent.builder().withPageNumber(1).withSheetName("指标 😀").withContent("First\n").build(),
                PageContent.builder().withPageNumber(2).withSheetName("空表").withIsBlank(true).withContent("").build(),
                PageContent.builder().withPageNumber(3).withSheetName("审计").withContent("Last\n").build());
        var document = ExtractedDocument.builder()
                .withMimeType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .withPages(pages).withContent("First\n").build();
        var warning = XlsxSheetCoverageCheck.check(source, document).warning().orElseThrow();
        assertTrue(warning.message().contains("3 '审计'"));
    }
}
