package dev.docindex.parser.xberg;

import dev.docindex.api.DocxPageHint;
import io.xberg.ExtractedDocument;
import io.xberg.PageUnitType;

import java.util.ArrayList;
import java.util.List;

final class XbergDocxPages {
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private XbergDocxPages() {
    }

    static List<DocxPageHint> map(ExtractedDocument document) {
        if (!DOCX.equals(document.mimeType()) || document.metadata() == null || document.pages() == null) {
            return List.of();
        }
        var structure = document.metadata().pages();
        // A lone unit can be the binding's default for an unpaginated document.
        if (structure == null || structure.unitType() != PageUnitType.PAGE || structure.totalCount() < 2) {
            return List.of();
        }

        var ranges = new XbergPageRanges(document.content(), structure.boundaries());
        var hints = new ArrayList<DocxPageHint>();
        int previousPage = 0;
        for (var page : document.pages()) {
            int number = page.pageNumber();
            if (number <= previousPage || number > structure.totalCount()) {
                return List.of();
            }
            previousPage = number;
            if (page.content() != null && !page.content().isBlank()) {
                var range = ranges.match(number, page.content());
                if (range != null) {
                    hints.add(new DocxPageHint(number, range.start(), range.end()));
                }
            }
        }
        return List.copyOf(hints);
    }
}
