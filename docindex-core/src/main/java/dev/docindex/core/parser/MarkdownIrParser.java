package dev.docindex.core.parser;

import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParsedDocument;
import dev.docindex.api.ParsedDocument.Block;
import dev.docindex.api.ParsedDocument.Kind;
import org.commonmark.node.Heading;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.text.TextContentRenderer;

import java.util.ArrayList;

/** Maps the top-level blocks in Xberg Markdown to the P0 document IR. */
public final class MarkdownIrParser {
    private final Parser parser = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS).build();
    private final TextContentRenderer textRenderer = TextContentRenderer.builder().build();

    public ParsedDocument parse(InputSnapshot snapshot, String markdown) {
        var headings = new ArrayList<Title>();
        var blocks = new ArrayList<Block>();
        Node root = parser.parse(markdown);
        for (Node node = root.getFirstChild(); node != null; node = node.getNext()) {
            Kind kind;
            if (node instanceof Heading heading) {
                kind = Kind.HEADING;
                while (!headings.isEmpty() && headings.getLast().level() >= heading.getLevel()) {
                    headings.removeLast();
                }
                headings.add(new Title(heading.getLevel(), textRenderer.render(heading).strip()));
            } else if (node instanceof Paragraph) {
                kind = Kind.PARAGRAPH;
            } else {
                kind = Kind.OTHER;
            }

            var spans = node.getSourceSpans();
            if (spans.isEmpty()) {
                throw new IllegalArgumentException("Markdown block has no source range");
            }
            int start = spans.getFirst().getInputIndex();
            var last = spans.getLast();
            int end = last.getInputIndex() + last.getLength();
            blocks.add(new Block(blocks.size(), kind, headings.stream().map(Title::text).toList(),
                    markdown.substring(start, end), start, end));
        }
        return new ParsedDocument(ParsedDocument.SCHEMA_VERSION, snapshot, blocks);
    }

    private record Title(int level, String text) {
    }
}
