package dev.docindex.parser.xberg;

import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.api.PptxSlideCoverage.Range;
import dev.docindex.api.PptxSlideCoverage.Slide;
import io.xberg.ExtractedDocument;
import io.xberg.PageUnitType;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class XbergPptxSlides {
    private static final String PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation";

    private XbergPptxSlides() {
    }

    static boolean isPresentation(ExtractedDocument document) {
        return PPTX.equals(document.mimeType());
    }

    static PptxSlideCoverage map(Path snapshot, ExtractedDocument document) throws IOException {
        if (!isPresentation(document)) {
            return null;
        }
        var structure = document.metadata() == null ? null : document.metadata().pages();
        int nativeCount = structure == null || structure.unitType() != PageUnitType.SLIDE ? 0 : structure.totalCount();
        var source = PptxSlideSource.read(snapshot, nativeCount);
        int expected = source.expectedSlides();
        if (expected == 0 || source.parts().size() != expected || document.pages() == null) {
            return new PptxSlideCoverage(expected, false, List.of());
        }
        var ranges = new XbergPageRanges(document.content(), structure.boundaries());
        var slides = new ArrayList<Slide>();
        int previous = 0;
        for (var page : document.pages()) {
            int number = page.pageNumber();
            if (number <= previous || number > expected) {
                return new PptxSlideCoverage(expected, false, List.of());
            }
            previous = number;
            var range = XbergPageRanges.hasText(page.content()) ? ranges.match(number, page.content()) : null;
            var part = source.parts().get(number - 1);
            slides.add(new Slide(part.position(), part.hidden(), page.speakerNotes(),
                    range == null ? null : new Range(range.start(), range.end()),
                    part.emptyBody() && page.content() != null && page.content().isBlank()));
        }
        return new PptxSlideCoverage(expected, true, slides);
    }
}
