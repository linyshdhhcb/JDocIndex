package dev.docindex.core.parser;

import dev.docindex.api.EmbeddingText;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParsedDocument;
import dev.docindex.api.ParsedDocument.Block;
import dev.docindex.api.ParsedDocument.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Strict text only. All offsets refer to the unmodified Markdown artifact, including CRLF and surrogate pairs. */
final class StructuredText {
    static final String SUFFIX = "-text-structured-v1";
    private static final int ISSUE_LIMIT = 64;
    private static final int LINE_LIMIT = 10000;

    record Issue(String code, int markdownStart, int markdownEnd) {}
    record Evidence(String profile, List<String> embeddingFields, List<Issue> issues, String documentSha256) {}
    private record Line(int start, int end, String text) {}

    private final int maxPoints;
    private final int maxTokens;
    private final List<Issue> issues = new ArrayList<>();
    private final List<Block> blocks = new ArrayList<>();

    StructuredText(int maxPoints, int maxTokens) {
        this.maxPoints = maxPoints;
        this.maxTokens = maxTokens;
    }

    static String profile(String configured, InputSnapshot input) {
        if (!configured.endsWith(SUFFIX)) return configured;
        String file = input.path().getFileName().toString().toLowerCase(Locale.ROOT);
        return file.endsWith(".txt") || file.endsWith(".md")
                ? configured : configured.substring(0, configured.length() - SUFFIX.length());
    }

    boolean blocked() {
        return !issues.isEmpty();
    }

    Evidence evidence(String documentSha256) {
        return new Evidence("structured-v1", List.of("headingPath", "text"), List.copyOf(issues), documentSha256);
    }

    ParsedDocument split(ParsedDocument source, String markdown) {
        boolean plain = source.input().path().getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".txt");
        if (markdown.lines().limit(LINE_LIMIT + 1).count() > LINE_LIMIT) {
            issues.add(new Issue("TEXT_LINE_LIMIT", 0, markdown.length()));
            return source;
        }
        for (var block : source.blocks()) {
            if (block.kind() == Kind.PARAGRAPH || block.kind() == Kind.TABLE) {
                segment(block, markdown, plain);
            } else {
                append(block.kind(), block.headingPath(), markdown, block.markdownStart(), block.markdownEnd());
            }
        }
        return new ParsedDocument(source.schemaVersion(), source.input(), blocks);
    }

    private void segment(Block block, String markdown, boolean plain) {
        var lines = new ArrayList<Line>();
        int start = block.markdownStart();
        for (String text : block.rawContent().lines().toList()) {
            int end = start + text.length();
            lines.add(new Line(start, end, text));
            start = end;
            if (start < block.markdownEnd() && markdown.charAt(start) == '\r') start++;
            if (start < block.markdownEnd() && markdown.charAt(start) == '\n') start++;
        }
        for (int i = 0; i < lines.size();) {
            var first = lines.get(i);
            int next = i + 1;
            if (tableStart(lines, i)) {
                next = tableEnd(lines, i, block.headingPath(), markdown);
                append(Kind.TABLE, block.headingPath(), markdown, first.start(), lines.get(next - 1).end());
            } else {
                if (tableLike(lines, i)) issue("TABLE_HEADER_AMBIGUOUS", first);
                while (!plain && next < lines.size() && !tableStart(lines, next) && !tableLike(lines, next)) next++;
                append(Kind.PARAGRAPH, block.headingPath(), markdown, first.start(), lines.get(next - 1).end());
            }
            i = next;
        }
    }

    private void append(Kind kind, List<String> path, String markdown, int start, int end) {
        if (end > start) blocks.add(new Block(blocks.size(), kind, path, markdown.substring(start, end), start, end));
    }

    private static boolean tableLike(List<Line> lines, int index) {
        String text = lines.get(index).text().strip();
        return text.startsWith("|") || text.endsWith("|") || text.contains("|")
                && index + 1 < lines.size() && lines.get(index + 1).text().contains("|");
    }

    private static boolean tableStart(List<Line> lines, int i) {
        if (i + 1 >= lines.size() || !lines.get(i).text().contains("|")) return false;
        String divider = lines.get(i + 1).text();
        if (!divider.contains("|")) return false;
        for (String cell : cells(divider)) if (!cell.strip().matches(":?-{3,}:?")) return false;
        return true;
    }

    private static String[] cells(String text) {
        String row = text.strip();
        if (row.startsWith("|")) row = row.substring(1);
        if (row.endsWith("|")) row = row.substring(0, row.length() - 1);
        return row.split("\\|", -1);
    }

    private int tableEnd(List<Line> lines, int start, List<String> path, String markdown) {
        var header = lines.get(start);
        var divider = lines.get(start + 1);
        int columns = cells(divider.text()).length;
        if (!validColumns(header, columns)) issue("TABLE_COLUMN_MISMATCH", header);
        for (String title : cells(header.text())) {
            if (title.isBlank()) {
                issue("TABLE_HEADER_AMBIGUOUS", header);
                break;
            }
        }
        if (start + 2 == lines.size() || !lines.get(start + 2).text().contains("|")) {
            issue("TABLE_MISSING_ROWS", header);
            return start + 2;
        }
        int firstData = lines.get(start + 2).start();
        if (markdown.charAt(firstData - 1) != '\n') issue("TABLE_BOUNDARY_AMBIGUOUS", divider);
        String prefix = EmbeddingText.prefix(path) + markdown.substring(header.start(), firstData);
        int points = maxPoints - prefix.codePointCount(0, prefix.length());
        int tokens = maxTokens - EmbeddingText.estimate(prefix);
        int next = start + 2;
        while (next < lines.size() && lines.get(next).text().contains("|")) {
            var row = lines.get(next);
            if (tableStart(lines, next)) {
                issue("TABLE_BOUNDARY_AMBIGUOUS", row);
                break;
            }
            if (!validColumns(row, columns)) issue("TABLE_COLUMN_MISMATCH", row);
            if (row.text().codePointCount(0, row.text().length()) > points || EmbeddingText.estimate(row.text()) > tokens) {
                issue("TABLE_ROW_OVER_BUDGET", row);
            }
            next++;
        }
        return next;
    }

    private static boolean validColumns(Line line, int columns) {
        // Escaped delimiters and code spans need a richer cell parser. Do not infer their column boundaries.
        return !line.text().contains("\\|") && !line.text().contains("`") && cells(line.text()).length == columns;
    }

    private void issue(String code, Line line) {
        if (issues.size() < ISSUE_LIMIT) issues.add(new Issue(code, line.start(), line.end()));
    }
}
