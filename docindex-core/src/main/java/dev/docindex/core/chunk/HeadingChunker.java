package dev.docindex.core.chunk;

import dev.docindex.api.DocumentChunk;
import dev.docindex.core.clean.DocumentCleaner;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.DocumentChunk.SourceRange;
import dev.docindex.api.ParsedDocument;
import dev.docindex.api.ParsedDocument.Block;
import dev.docindex.api.ParsedDocument.Kind;
import dev.docindex.api.XlsxSheet;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Groups prose by heading and keeps structured blocks within their source unit. */
public final class HeadingChunker {
    private static final String SEPARATOR = "\n\n";
    private final int maxCodePoints;

    public HeadingChunker(int maxCodePoints) {
        if (maxCodePoints < 1) {
            throw new IllegalArgumentException("Chunk size must be positive");
        }
        this.maxCodePoints = maxCodePoints;
    }

    public List<DocumentChunk> chunk(ParsedDocument document, Scope scope) {
        return chunk(document, scope, new DocumentCleaner().clean(document));
    }

    public List<DocumentChunk> chunk(ParsedDocument document, Scope scope, DocumentCleaner.Result cleaned) {
        Objects.requireNonNull(scope, "scope");
        var chunks = new ArrayList<DocumentChunk>();
        var group = new ArrayList<Block>();
        for (Block block : document.blocks()) {
            if (block.kind() != Kind.PARAGRAPH && block.kind() != Kind.FORMULA) {
                flushGroup(group, scope, chunks, document.xlsxSheets(), cleaned);
                if (block.kind() != Kind.HEADING && block.kind() != Kind.OTHER) {
                    group.add(block);
                    flushGroup(group, scope, chunks, document.xlsxSheets(), cleaned);
                }
                continue;
            }
            if (!group.isEmpty() && (!group.getFirst().headingPath().equals(block.headingPath())
                    || !Objects.equals(group.getFirst().pptxSlide(), block.pptxSlide())
                    || !Objects.equals(group.getFirst().xlsxSheet(), block.xlsxSheet()))) {
                flushGroup(group, scope, chunks, document.xlsxSheets(), cleaned);
            }
            group.add(block);
        }
        flushGroup(group, scope, chunks, document.xlsxSheets(), cleaned);
        return List.copyOf(chunks);
    }

    private void flushGroup(List<Block> group, Scope scope, List<DocumentChunk> chunks, List<XlsxSheet> sheets,
                            DocumentCleaner.Result cleaned) {
        if (group.isEmpty()) {
            return;
        }
        var first = group.getFirst();
        var ref = first.xlsxSheet();
        XlsxSheet worksheet = null;
        if (ref != null && ref.position() <= sheets.size()) {
            var sheet = sheets.get(ref.position() - 1);
            if (ref.equals(sheet.source())) {
                worksheet = sheet;
            }
        }
        var batch = new Batch(first, scope, chunks, worksheet);
        int budget = maxCodePoints - points(batch.prefix);
        if (budget < 1) {
            throw new IllegalArgumentException("Heading prefix leaves no room for paragraph text");
        }
        for (Block block : group) {
            var entry = cleaned.blocks().get(block.ordinal());
            if (!entry.rawContent().equals(block.rawContent())) {
                throw new IllegalArgumentException("Cleaning result belongs to a different document");
            }
            batch.text = entry.cleanedContent();
            batch.offsets = DocumentCleaner.boundaries(entry);
            int length = points(batch.text);
            if (block.kind() == Kind.FORMULA && length > budget) {
                batch.flush();
                batch.append(block, 0, batch.text.length(), length);
                batch.flush();
                continue;
            }
            if (length > budget) {
                batch.flush();
                if (block.kind() == Kind.CODE || block.kind() == Kind.LIST || block.kind() == Kind.QUOTE) {
                    splitLines(block, budget, batch);
                } else if (!splitTable(block, budget, batch)) {
                    split(block, budget, batch);
                }
                continue;
            }
            if (!batch.body.isEmpty() && length > budget - batch.bodyPoints - SEPARATOR.length()) {
                batch.flush();
            }
            batch.append(block, 0, batch.text.length(), length);
        }
        batch.flush();
        group.clear();
    }

    private static void splitLines(Block block, int budget, Batch batch) {
        String text = batch.text;
        int remaining = points(text);
        for (int start = 0; start < text.length();) {
            int end = text.offsetByCodePoints(start, Math.min(budget, remaining));
            if (end < text.length()) {
                int lf = text.lastIndexOf('\n', end - 1);
                if (lf >= start && !text.substring(start, lf + 1).isBlank()) {
                    end = lf + 1;
                }
            }
            int length = text.codePointCount(start, end);
            remaining -= length;
            batch.append(block, start, end, length);
            batch.flush();
            start = end;
        }
    }

    private static void split(Block block, int budget, Batch batch) {
        String text = batch.text;
        var sentences = BreakIterator.getSentenceInstance(Locale.ROOT);
        sentences.setText(text);
        int remaining = points(text);
        int start = 0;
        int nextBoundary = sentences.next();
        while (remaining > 0) {
            int end = text.offsetByCodePoints(start, Math.min(budget, remaining));
            int boundary = start;
            while (nextBoundary != BreakIterator.DONE && nextBoundary <= end) {
                boundary = nextBoundary;
                nextBoundary = sentences.next();
            }
            if (boundary > start) {
                end = boundary;
            }
            int length = text.codePointCount(start, end);
            batch.append(block, start, end, length);
            batch.flush();
            remaining -= length;
            start = end;
        }
    }

    private static int points(String text) {
        return text.codePointCount(0, text.length());
    }

    private static XlsxSheet.Table renderedTable(Block block) {
        if (block.kind() != Kind.TABLE) {
            return null;
        }
        var rows = new ArrayList<XlsxSheet.Range>();
        String raw = block.rawContent();
        int start = 0;
        int line = 0;
        int columns = 0;
        for (var it = raw.lines().iterator(); it.hasNext();) {
            String value = it.next();
            if (++line == 2) {
                String divider = value.strip();
                columns = (int) divider.chars().filter(c -> c == '|').count() + 1
                        - (divider.startsWith("|") ? 1 : 0) - (divider.endsWith("|") ? 1 : 0);
            } else {
                if (value.isBlank() || !value.contains("|")) {
                    return null;
                }
                int from = block.markdownStart() + start;
                rows.add(new XlsxSheet.Range(from, from + value.length()));
            }
            start += value.length();
            if (start < raw.length() && raw.charAt(start) == '\r') {
                start++;
            }
            if (start < raw.length() && raw.charAt(start) == '\n') {
                start++;
            }
        }
        return columns > 0 ? new XlsxSheet.Table(columns, rows) : null;
    }

    private static boolean splitTable(Block block, int budget, Batch batch) {
        if (batch.table == null || batch.table.rows().size() < 2) {
            return false;
        }
        var rows = batch.table.rows();
        int origin = block.markdownStart();
        if (rows.getFirst().start() != origin || rows.getLast().end() != block.markdownEnd()) {
            return false;
        }
        String text = batch.text;
        // Include the original column header and its Markdown divider. The next LF joins them to the data.
        int headerEnd = rows.get(1).start() - origin - 1;
        if (headerEnd < rows.getFirst().end() - origin || text.charAt(headerEnd) != '\n') {
            return false;
        }
        int headerPoints = text.codePointCount(0, headerEnd);
        int capacity = budget - headerPoints - 1;
        if (capacity < 1) {
            return false;
        }
        for (int i = 1; i < rows.size();) {
            var row = rows.get(i++);
            int start = row.start() - origin;
            int end = row.end() - origin;
            int used = text.codePointCount(start, end);
            if (used > capacity) {
                while (used > 0) {
                    int count = Math.min(used, capacity);
                    int stop = text.offsetByCodePoints(start, count);
                    batch.tableGroup(block, headerEnd, headerPoints, start, stop, count);
                    start = stop;
                    used -= count;
                }
                continue;
            }
            while (i < rows.size()) {
                int next = rows.get(i).end() - origin;
                int extra = text.codePointCount(end, next);
                if (extra > capacity - used) {
                    break;
                }
                used += extra;
                end = next;
                i++;
            }
            batch.tableGroup(block, headerEnd, headerPoints, start, end, used);
        }
        return true;
    }

    private static String chunkId(Scope scope, int ordinal) {
        var digest = sha256();
        for (String part : List.of(scope.namespace(), scope.collection(), scope.sourceId())) {
            byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            digest.update(bytes);
        }
        digest.update(ByteBuffer.allocate(Long.BYTES + Integer.BYTES)
                .putLong(scope.generation()).putInt(ordinal).array());
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static final class Batch {
        private final List<String> headings;
        private final Scope scope;
        private final List<DocumentChunk> chunks;
        private final String prefix;
        private final Kind kind;
        private final String language;
        private boolean formula;
        private final XlsxSheet worksheet;
        private final XlsxSheet.Table table;
        private final StringBuilder body = new StringBuilder();
        private final List<SourceRange> ranges = new ArrayList<>();
        private int bodyPoints;
        private String text;
        private int[] offsets;

        private Batch(Block first, Scope scope, List<DocumentChunk> chunks, XlsxSheet worksheet) {
            this.worksheet = worksheet;
            this.table = worksheet == null ? renderedTable(first) : worksheet.table();
            this.headings = first.headingPath();
            this.kind = first.kind();
            this.language = kind == Kind.CODE ? language(first.rawContent()) : null;
            this.scope = scope;
            this.chunks = chunks;
            String heading = String.join(" > ", headings);
            this.prefix = heading.isBlank() ? "" : heading + SEPARATOR;
        }

        private static String language(String raw) {
            var matcher = java.util.regex.Pattern.compile("^ {0,3}(?:`{3,}|~{3,})[ \\t]*([a-zA-Z0-9_+.#-]+)")
                    .matcher(raw);
            return matcher.find() ? matcher.group(1) : null;
        }

        private void append(Block block, int start, int end, int length) {
            if (!body.isEmpty()) {
                body.append(SEPARATOR);
                bodyPoints += SEPARATOR.length();
            }
            appendRange(block, start, end, length);
        }

        private void tableGroup(Block block, int headerEnd, int headerPoints, int start, int end, int points) {
            appendRange(block, 0, headerEnd, headerPoints);
            body.append('\n');
            bodyPoints++;
            appendRange(block, start, end, points);
            flush();
        }

        private void appendRange(Block block, int start, int end, int length) {
            formula |= block.kind() == Kind.FORMULA;
            body.append(text, start, end);
            bodyPoints += length;
            int from = block.markdownStart() + (offsets == null ? start : offsets[start]);
            int to = block.markdownStart() + (offsets == null ? end : offsets[end]);
            var rows = table == null ? null : table.rowsFor(from, to);
            String cells = worksheet == null ? null : worksheet.cellRange(rows, from, to);
            ranges.add(new SourceRange(block.ordinal(), from, to, block.pdfPage(), block.docxPageHint(),
                    block.pptxSlide(), block.xlsxSheet(), worksheet == null ? null : rows, cells,
                    rows == null ? null : new DocumentChunk.TableSlice("b" + block.ordinal(), rows.firstRow(), rows.lastRow())));
        }

        private void flush() {
            if (ranges.isEmpty()) {
                return;
            }
            String text = body.toString();
            String input = prefix + text;
            String hash = HexFormat.of().formatHex(sha256().digest(input.getBytes(StandardCharsets.UTF_8)));
            int ordinal = chunks.size();
            chunks.add(new DocumentChunk(chunkId(scope, ordinal), ordinal, headings, text, input, hash, ranges,
                    formula ? Kind.FORMULA : kind == Kind.FORMULA ? Kind.PARAGRAPH : kind, language));
            formula = false;
            body.setLength(0);
            bodyPoints = 0;
            ranges.clear();
        }
    }
}
