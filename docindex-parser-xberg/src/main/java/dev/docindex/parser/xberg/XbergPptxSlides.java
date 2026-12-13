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
        var fallback = structure.boundaries() == null || structure.boundaries().isEmpty()
                ? sequential(document.content(), document.pages().stream().map(io.xberg.PageContent::content).toList())
                : List.<Range>of();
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
                    range != null ? new Range(range.start(), range.end())
                            : fallback.isEmpty() ? null : fallback.get(slides.size()),
                    part.emptyBody() && page.content() != null && page.content().isBlank()));
        }
        return new PptxSlideCoverage(expected, true, slides);
    }

    private static final java.util.regex.Pattern IMAGE =
            java.util.regex.Pattern.compile("(!\\[[^\\]\\r\\n]*\\]\\(image_)([0-9]{1,9})([.][a-zA-Z0-9]+)\\)");

    // Xberg 1.5.4 sometimes omits boundaries and restarts image numbering on each slide.
    // Require an exact reconstruction of the entire export before attributing any text.
    static List<Range> sequential(String markdown, List<String> pages) {
        var ranges = new ArrayList<Range>();
        int cursor = 0;
        int globalImage = 0;
        for (String body : pages) {
            if (body == null) return List.of();
            var matcher = IMAGE.matcher(body);
            var formatted = new StringBuilder();
            int localImage = 0;
            while (matcher.find()) {
                if (!matcher.group(2).equals(Integer.toString(localImage++))) return List.of();
                matcher.appendReplacement(formatted, java.util.regex.Matcher.quoteReplacement(
                        matcher.group(1) + globalImage++ + matcher.group(3) + ")"));
            }
            String text = matcher.appendTail(formatted).toString();
            int start = cursor;
            for (int i = 0; i < text.length(); i++) {
                if (markdown.startsWith("\n\n<!-- end list -->", cursor)
                        && !text.startsWith("\n\n<!-- end list -->", i)) {
                    cursor += "\n\n<!-- end list -->".length();
                }
                if (cursor >= markdown.length() || markdown.charAt(cursor++) != text.charAt(i)) return List.of();
            }
            // Image-only bodies still require OCR or review. Never certify them as text.
            ranges.add(XbergPageRanges.hasText(body) ? new Range(start, cursor) : null);
            if (ranges.size() < pages.size()) {
                if (cursor >= markdown.length() || markdown.charAt(cursor++) != '\n') return List.of();
            }
        }
        return cursor == markdown.length() ? ranges : List.of();
    }
}
