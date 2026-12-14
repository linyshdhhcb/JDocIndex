package dev.docindex.parser.xberg;

import dev.docindex.api.PdfPageCoverage.MarkdownRange;
import dev.docindex.api.PdfPageCoverage.Page;
import dev.docindex.api.PdfPageCoverage.State;
import io.xberg.ExtractedDocument;
import io.xberg.Metadata;
import io.xberg.OcrPageFailure;
import io.xberg.PageBoundary;
import io.xberg.PageContent;
import io.xberg.PageStructure;
import io.xberg.PageUnitType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class XbergPdfPagesTest {
    @Test
    void distinguishesAnOmittedPageFromAnImagePlaceholder() {
        var structure = new PageStructure(2, PageUnitType.PAGE, List.of(), List.of());
        var document = ExtractedDocument.builder().withMimeType("application/pdf").withContent("![](image_0.png)")
                .withMetadata(Metadata.builder().withPages(structure).build())
                .withPages(List.of(PageContent.builder().withPageNumber(2).withContent("![](image_0.png)").build()))
                .build();
        assertEquals(List.of(new Page(1, State.NOT_PROCESSED, null), new Page(2, State.EMPTY_OR_UNEXTRACTED, null)),
                XbergPdfPages.map(document).pages());
    }

    @Test
    void withholdsAttributionForMismatchedContentAndReportedOcrFailures() {
        var structure = new PageStructure(3, PageUnitType.PAGE,
                List.of(new PageBoundary(0, 5, 1), new PageBoundary(5, 11, 2), new PageBoundary(11, 16, 3)),
                List.of());
        var document = ExtractedDocument.builder().withMimeType("application/pdf").withContent("Good\nWrong\nTail\n")
                .withMetadata(Metadata.builder().withPages(structure).build())
                .withPages(List.of(
                        PageContent.builder().withPageNumber(1).withContent("Good\n").build(),
                        PageContent.builder().withPageNumber(2).withContent("Other\n").build(),
                        PageContent.builder().withPageNumber(3).withContent("Tail\n").build()))
                .withOcrPageFailures(List.of(new OcrPageFailure(3, "OCR could not verify the page", true)))
                .build();

        assertEquals(List.of(new Page(1, State.PROCESSED_NONEMPTY, new MarkdownRange(0, 5)),
                new Page(2, State.PROCESSED_NONEMPTY, null), new Page(3, State.OCR_FAILED, null)),
                XbergPdfPages.map(document).pages());
    }
}
