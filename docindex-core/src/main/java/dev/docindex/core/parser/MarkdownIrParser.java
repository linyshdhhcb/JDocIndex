package dev.docindex.core.parser;

import dev.docindex.api.DocumentStructure;
import dev.docindex.api.DocxPageHint;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParsedDocument;
import dev.docindex.api.ParsedDocument.Block;
import dev.docindex.api.ParsedDocument.Kind;
import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.api.XlsxSheet;
import org.commonmark.node.Heading;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.ListBlock;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.text.TextContentRenderer;

import java.util.ArrayList;
import java.util.List;

/** Maps the top-level blocks in Xberg Markdown to the P0 document IR. */
public final class MarkdownIrParser {
    private final Parser parser = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS).build();
    private final TextContentRenderer textRenderer = TextContentRenderer.builder().build();

    public ParsedDocument parse(InputSnapshot snapshot, String markdown) {
        return parse(snapshot, markdown, null);
    }

    public ParsedDocument parse(InputSnapshot snapshot, String markdown, PdfPageCoverage pdfPageCoverage) {
        return parse(snapshot, markdown, pdfPageCoverage, ParserDiagnostics.EMPTY, List.of(), null);
    }

    ParsedDocument parse(InputSnapshot snapshot, String markdown, PdfPageCoverage pdfPageCoverage,
                         ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage slides) {
        return parse(snapshot, markdown, pdfPageCoverage, diagnostics, docxPageHints, slides, List.of());
    }

    ParsedDocument parse(InputSnapshot snapshot, String markdown, PdfPageCoverage pdfPageCoverage,
                         ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage slides,
                         List<XlsxSheet> sheets) {
        return parse(snapshot, markdown, pdfPageCoverage, diagnostics, docxPageHints, slides, sheets, null);
    }

    ParsedDocument parse(InputSnapshot snapshot, String markdown, PdfPageCoverage pdfPageCoverage,
                         ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage slides,
                         List<XlsxSheet> sheets, DocumentStructure structure) {
        var headings = new ArrayList<Title>();
        var blocks = new ArrayList<Block>();
        List<PageRange> mappedPages;
        if (!sheets.isEmpty()) {
            mappedPages = sheets.stream().filter(sheet -> sheet.body() != null)
                    .map(sheet -> new PageRange(sheet.source().position(), sheet.body().start(), sheet.body().end())).toList();
        } else if (slides != null) {
            mappedPages = slides.slides().stream().filter(slide -> slide.body() != null)
                    .map(slide -> new PageRange(slide.number(), slide.body().start(), slide.body().end())).toList();
        } else if (pdfPageCoverage != null) {
            mappedPages = pdfPageCoverage.pages().stream().filter(page -> page.markdownRange() != null)
                    .map(page -> new PageRange(page.number(), page.markdownRange().start(), page.markdownRange().end()))
                    .toList();
        } else {
            mappedPages = docxPageHints.stream()
                    .map(hint -> new PageRange(hint.page(), hint.markdownStart(), hint.markdownEnd())).toList();
        }
        int pageIndex = 0;
        Integer previousUnit = null;
        Node root = parser.parse(markdown);
        for (Node node = root.getFirstChild(); node != null; node = node.getNext()) {
            var spans = node.getSourceSpans();
            if (spans.isEmpty()) {
                throw new IllegalArgumentException("Markdown block has no source range");
            }
            int start = spans.getFirst().getInputIndex();
            var last = spans.getLast();
            int end = last.getInputIndex() + last.getLength();
            while (pageIndex < mappedPages.size() && mappedPages.get(pageIndex).end() <= start) {
                pageIndex++;
            }
            Integer sourcePage = null;
            if (pageIndex < mappedPages.size()) {
                var page = mappedPages.get(pageIndex);
                if (page.start() <= start && end <= page.end()) {
                    sourcePage = page.number();
                }
            }
            if ((slides != null || !sheets.isEmpty()) && (sourcePage == null || !sourcePage.equals(previousUnit))) {
                headings.clear();
            }
            previousUnit = sourcePage;
            Kind kind;
            if (node instanceof Heading heading) {
                kind = Kind.HEADING;
                while (!headings.isEmpty() && headings.getLast().level() >= heading.getLevel()) {
                    headings.removeLast();
                }
                headings.add(new Title(heading.getLevel(), textRenderer.render(heading).strip()));
            } else if (node instanceof Paragraph) {
                String raw = markdown.substring(start, end);
                if (raw.startsWith("$$") && raw.endsWith("$$") && raw.length() > 4
                        || raw.startsWith("\\[") && raw.endsWith("\\]")) {
                    kind = Kind.FORMULA;
                } else {
                    kind = table(raw) ? Kind.TABLE : Kind.PARAGRAPH;
                }
            } else if (node instanceof FencedCodeBlock || node instanceof IndentedCodeBlock) {
                kind = Kind.CODE;
            } else if (node instanceof ListBlock) {
                kind = Kind.LIST;
            } else if (node instanceof BlockQuote) {
                kind = Kind.QUOTE;
            } else {
                kind = Kind.OTHER;
            }

            blocks.add(new Block(blocks.size(), kind, headings.stream().map(Title::text).toList(),
                    markdown.substring(start, end), start, end, pdfPageCoverage == null ? null : sourcePage,
                    !docxPageHints.isEmpty() ? sourcePage : null, slides == null ? null : sourcePage,
                    sheets.isEmpty() || sourcePage == null ? null : sheets.get(sourcePage - 1).source()));
        }
        return new ParsedDocument(ParsedDocument.SCHEMA_VERSION, snapshot, blocks, pdfPageCoverage, diagnostics,
                docxPageHints, slides, sheets, structure);
    }

    private static boolean table(String raw) {
        if (raw.indexOf('|') < 0) {
            return false;
        }
        var lines = raw.lines().iterator();
        if (!lines.next().contains("|") || !lines.hasNext()) {
            return false;
        }
        String divider = lines.next().strip();
        if (!divider.contains("|")) {
            return false;
        }
        if (divider.startsWith("|")) {
            divider = divider.substring(1);
        }
        if (divider.endsWith("|")) {
            divider = divider.substring(0, divider.length() - 1);
        }
        for (String cell : divider.split("\\|", -1)) {
            if (!cell.strip().matches(":?-{3,}:?")) {
                return false;
            }
        }
        return true;
    }

    private record PageRange(int number, int start, int end) {
    }

    private record Title(int level, String text) {
    }
}
