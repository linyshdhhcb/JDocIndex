package dev.docindex.core.chunk;

import dev.docindex.api.DocumentChunk;
import dev.docindex.api.EmbeddingText;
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

    public static final int TARGET = 512;
    public static final int OVERLAP = 64;
    private final int xlsxHeaderRows;
    private final int targetTokens;
    private final int overlapTokens;

    public HeadingChunker(int maxCodePoints) {
        this(maxCodePoints, TARGET, OVERLAP);
    }

    public HeadingChunker(int maxCodePoints, int targetTokens, int overlapTokens) {
        this(maxCodePoints, targetTokens, overlapTokens, 1);
    }

    public HeadingChunker(int maxCodePoints, int targetTokens, int overlapTokens, int xlsxHeaderRows) {
        if (xlsxHeaderRows < 1 || xlsxHeaderRows > 32) throw new IllegalArgumentException("Expected 1..32 header rows");
        this.xlsxHeaderRows = xlsxHeaderRows;
        if (targetTokens < 1 || overlapTokens < 0 || overlapTokens >= targetTokens) {
            throw new IllegalArgumentException("Token overlap must be nonnegative and smaller than the target");
        }
        this.targetTokens = targetTokens;
        this.overlapTokens = overlapTokens;
        if (maxCodePoints < 1) {
            throw new IllegalArgumentException("Chunk size must be positive");
        }
        this.maxCodePoints = maxCodePoints;
    }

    /** Use the supplied Markdown blocks verbatim, without applying cleaning rules. */
    public List<DocumentChunk> chunkRaw(ParsedDocument document, Scope scope) {
        var entries = document.blocks().stream()
                .map(b -> new DocumentCleaner.Entry("b" + b.ordinal(), b.rawContent(), b.rawContent(), List.of()))
                .toList();
        return chunk(document, scope, new DocumentCleaner.Result("raw-v1", document.input().sha256(),
                "MARKDOWN_UTF16", entries));
    }

    public List<DocumentChunk> chunk(ParsedDocument document, Scope scope) {
        return chunk(document, scope, new DocumentCleaner().clean(document));
    }

    public List<DocumentChunk> chunk(ParsedDocument document, Scope scope, DocumentCleaner.Result cleaned) {
        Objects.requireNonNull(scope, "scope");
        var chunks = new ArrayList<DocumentChunk>();
        var group = new ArrayList<Block>();
        var excludedTitles = new java.util.BitSet();
        boolean independent = document.parserProfile() != null && document.parserProfile().endsWith("-text-structured-v1");
        for (Block block : document.blocks()) {
            var entry = cleaned.blocks().get(block.ordinal());
            boolean excluded = entry.cleanedContent().isEmpty()
                    && entry.rawContent().equals(block.rawContent())
                    && entry.changes().stream().anyMatch(c -> c.action().equals("EXCLUDE"));
            // Heading paths are inherited. Drop only the approved occurrence until its scope ends.
            if (block.kind() == Kind.HEADING) {
                int depth = block.headingPath().size() - 1;
                excludedTitles.clear(Math.max(0, depth), Integer.MAX_VALUE);
                if (excluded && depth >= 0) excludedTitles.set(depth);
            } else if (!excludedTitles.isEmpty()) {
                var path = new ArrayList<>(block.headingPath());
                for (int i = path.size() - 1; i >= 0; i--) {
                    if (excludedTitles.get(i)) path.remove(i);
                }
                block = new Block(block.ordinal(), block.kind(), List.copyOf(path), block.rawContent(),
                        block.markdownStart(), block.markdownEnd(), block.pdfPage(), block.docxPageHint(),
                        block.pptxSlide(), block.xlsxSheet());
            }
            if (excluded && (block.kind() == Kind.PARAGRAPH || block.kind() == Kind.LIST)) {
                flushGroup(group, scope, chunks, document.xlsxSheets(), cleaned);
                continue;
            }
            if (block.kind() != Kind.PARAGRAPH && block.kind() != Kind.FORMULA) {
                flushGroup(group, scope, chunks, document.xlsxSheets(), cleaned);
                if (block.kind() != Kind.HEADING && block.kind() != Kind.OTHER) {
                    group.add(block);
                    flushGroup(group, scope, chunks, document.xlsxSheets(), cleaned);
                }
                continue;
            }
            if (!group.isEmpty() && (independent || !group.getFirst().headingPath().equals(block.headingPath())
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
        var batch = new Batch(first, scope, chunks, worksheet, targetTokens);
        int budget = maxCodePoints - points(batch.prefix);
        if (budget < 1 || batch.tokens < 1) {
            throw new BudgetExceeded("HEADING_EXHAUSTS_BUDGET");
        }
        for (Block block : group) {
            var entry = cleaned.blocks().get(block.ordinal());
            if (!entry.rawContent().equals(block.rawContent())) {
                throw new IllegalArgumentException("Cleaning result belongs to a different document");
            }
            batch.text = entry.cleanedContent();
            batch.offsets = DocumentCleaner.boundaries(entry);
            int length = points(batch.text);
            int tokens = EmbeddingText.estimate(batch.text);
            boolean tooLarge = length > budget || tokens > batch.tokens;
            if (block.kind() == Kind.FORMULA && tooLarge) {
                batch.flush();
                batch.append(block, 0, batch.text.length(), length);
                batch.flush();
                continue;
            }
            if (tooLarge) {
                batch.flush();
                if (block.kind() == Kind.CODE || block.kind() == Kind.LIST || block.kind() == Kind.QUOTE) {
                    splitLines(block, budget, batch);
                } else if (!splitTable(block, budget, batch)) {
                    split(block, budget, batch);
                }
                continue;
            }
            if (!batch.body.isEmpty() && (length > budget - batch.bodyPoints - SEPARATOR.length()
                    || tokens > batch.tokens - batch.bodyTokens)) {
                batch.flush();
            }
            batch.append(block, 0, batch.text.length(), length);
            batch.bodyTokens += tokens;
        }
        batch.flush();
        group.clear();
    }

    private static void splitLines(Block block, int budget, Batch batch) {
        String text = batch.text;
        int remaining = points(text);
        for (int start = 0; start < text.length();) {
            int stop = text.offsetByCodePoints(start, Math.min(budget, remaining));
            int end = EmbeddingText.fit(text, start, stop, batch.tokens);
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

    private void split(Block block, int budget, Batch batch) {
        String text = batch.text;
        var sentences = BreakIterator.getSentenceInstance(Locale.ROOT);
        sentences.setText(text);
        int remaining = points(text);
        int start = 0;
        int nextBoundary = sentences.next();
        while (remaining > 0) {
            int stop = text.offsetByCodePoints(start, Math.min(budget, remaining));
            int end = EmbeddingText.fit(text, start, stop, batch.tokens);
            boolean tokenBound = end < stop || (stop < text.length()
                    && EmbeddingText.estimate(text.substring(start, stop)) == batch.tokens);
            int boundary = start;
            while (nextBoundary != BreakIterator.DONE && nextBoundary <= end) {
                boundary = nextBoundary;
                nextBoundary = sentences.next();
            }
            // A hard cut just before a sentence separator can leave only its whitespace.
            if (boundary > start && !text.substring(start, boundary).isBlank()) {
                end = boundary;
            }
            int length = text.codePointCount(start, end);
            batch.append(block, start, end, length);
            batch.flush();
            remaining -= length;
            int previous = start;
            start = end;
            if (tokenBound && block.kind() == Kind.PARAGRAPH && overlapTokens > 0) {
                // Repeat only a suffix of a token-bound prose slice, never across a block boundary.
                int overlap = Math.min(overlapTokens, batch.tokens / 2);
                // A Latin or digit run can fit several code points per estimated token.
                int half = text.offsetByCodePoints(end, -(length / 2));
                int suffixTokens = EmbeddingText.estimate(text.substring(half, end));
                int candidate = EmbeddingText.fit(text, half, end, Math.max(0, suffixTokens - overlap));
                if (candidate > previous && candidate < end && !text.substring(candidate, end).isBlank()) {
                    start = candidate;
                    remaining += text.codePointCount(start, end);
                }
            }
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

    private boolean splitTable(Block block, int budget, Batch batch) {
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
        int headers = batch.worksheet == null ? 1 : xlsxHeaderRows;
        if (headers >= rows.size()) return false;
        int headerEnd = rows.get(headers).start() - origin - 1;
        if (headerEnd < rows.get(headers - 1).end() - origin || text.charAt(headerEnd) != '\n') {
            return false;
        }
        int headerPoints = text.codePointCount(0, headerEnd);
        int capacity = budget - headerPoints - 1;
        int tokenCapacity = batch.tokens - EmbeddingText.estimate(text.substring(0, headerEnd));
        if (capacity < 1 || tokenCapacity < 1) {
            if (headers > 1) throw new BudgetExceeded("XLSX_HEADERS_EXHAUST_BUDGET");
            return false;
        }
        for (int i = headers; i < rows.size();) {
            var row = rows.get(i++);
            int start = row.start() - origin;
            int end = row.end() - origin;
            int used = text.codePointCount(start, end);
            int usedTokens = EmbeddingText.estimate(text.substring(start, end));
            if (used > capacity || usedTokens > tokenCapacity) {
                while (used > 0) {
                    int count = Math.min(used, capacity);
                    int stop = EmbeddingText.fit(text, start, text.offsetByCodePoints(start, count), tokenCapacity);
                    count = text.codePointCount(start, stop);
                    batch.tableGroup(block, headerEnd, headerPoints, start, stop, count);
                    start = stop;
                    used -= count;
                }
                continue;
            }
            while (i < rows.size()) {
                int next = rows.get(i).end() - origin;
                int extra = text.codePointCount(end, next);
                int extraTokens = EmbeddingText.estimate(text.substring(end, next));
                if (extra > capacity - used || extraTokens > tokenCapacity - usedTokens) {
                    break;
                }
                used += extra;
                usedTokens += extraTokens;
                end = next;
                i++;
            }
            batch.tableGroup(block, headerEnd, headerPoints, start, end, used);
        }
        return true;
    }

    public static String chunkId(Scope scope, int ordinal) {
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

    public static final class BudgetExceeded extends IllegalArgumentException {
        private BudgetExceeded(String reason) {
            super(reason);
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
        private int bodyTokens;
        private final int tokens;
        private String text;
        private int[] offsets;

        private Batch(Block first, Scope scope, List<DocumentChunk> chunks, XlsxSheet worksheet,
                      int targetTokens) {
            this.worksheet = worksheet;
            this.table = worksheet == null ? renderedTable(first) : worksheet.table();
            this.headings = first.headingPath();
            this.kind = first.kind();
            this.language = kind == Kind.CODE ? language(first.rawContent()) : null;
            this.scope = scope;
            this.chunks = chunks;
            this.prefix = EmbeddingText.prefix(headings);
            this.tokens = targetTokens - EmbeddingText.estimate(prefix);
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
            if (text.isBlank()) {
                // Do not silently remove indentation or freeze an unembeddable whitespace slice.
                throw new BudgetExceeded("WHITESPACE_EXHAUSTS_BUDGET");
            }
            String input = prefix + text;
            String hash = HexFormat.of().formatHex(sha256().digest(input.getBytes(StandardCharsets.UTF_8)));
            int ordinal = chunks.size();
            chunks.add(new DocumentChunk(chunkId(scope, ordinal), ordinal, headings, text, input, hash, ranges,
                    formula ? Kind.FORMULA : kind == Kind.FORMULA ? Kind.PARAGRAPH : kind, language,
                    EmbeddingText.estimate(input)));
            formula = false;
            body.setLength(0);
            bodyPoints = 0;
            bodyTokens = 0;
            ranges.clear();
        }
    }
}
