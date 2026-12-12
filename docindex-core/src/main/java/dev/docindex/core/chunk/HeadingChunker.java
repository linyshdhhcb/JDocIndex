package dev.docindex.core.chunk;

import dev.docindex.api.DocumentChunk;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.DocumentChunk.SourceRange;
import dev.docindex.api.ParsedDocument;
import dev.docindex.api.ParsedDocument.Block;
import dev.docindex.api.ParsedDocument.Kind;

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

/** Groups P0 paragraph blocks by their enclosing headings within a Unicode code-point budget. */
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
        Objects.requireNonNull(scope, "scope");
        var chunks = new ArrayList<DocumentChunk>();
        var group = new ArrayList<Block>();
        for (Block block : document.blocks()) {
            if (block.kind() != Kind.PARAGRAPH) {
                flushGroup(group, scope, chunks);
                continue;
            }
            if (!group.isEmpty() && (!group.getFirst().headingPath().equals(block.headingPath())
                    || !Objects.equals(group.getFirst().pptxSlide(), block.pptxSlide())
                    || !Objects.equals(group.getFirst().xlsxSheet(), block.xlsxSheet()))) {
                flushGroup(group, scope, chunks);
            }
            group.add(block);
        }
        flushGroup(group, scope, chunks);
        return List.copyOf(chunks);
    }

    private void flushGroup(List<Block> group, Scope scope, List<DocumentChunk> chunks) {
        if (group.isEmpty()) {
            return;
        }
        var batch = new Batch(group.getFirst().headingPath(), scope, chunks);
        int budget = maxCodePoints - points(batch.prefix);
        if (budget < 1) {
            throw new IllegalArgumentException("Heading prefix leaves no room for paragraph text");
        }
        for (Block block : group) {
            int length = points(block.rawContent());
            if (length > budget) {
                batch.flush();
                split(block, budget, batch);
                continue;
            }
            if (!batch.body.isEmpty() && length > budget - batch.bodyPoints - SEPARATOR.length()) {
                batch.flush();
            }
            batch.append(block, 0, block.rawContent().length(), length);
        }
        batch.flush();
        group.clear();
    }

    private static void split(Block block, int budget, Batch batch) {
        String text = block.rawContent();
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
        private final StringBuilder body = new StringBuilder();
        private final List<SourceRange> ranges = new ArrayList<>();
        private int bodyPoints;

        private Batch(List<String> headings, Scope scope, List<DocumentChunk> chunks) {
            this.headings = headings;
            this.scope = scope;
            this.chunks = chunks;
            String heading = String.join(" > ", headings);
            this.prefix = heading.isBlank() ? "" : heading + SEPARATOR;
        }

        private void append(Block block, int start, int end, int length) {
            if (!body.isEmpty()) {
                body.append(SEPARATOR);
                bodyPoints += SEPARATOR.length();
            }
            body.append(block.rawContent(), start, end);
            bodyPoints += length;
            ranges.add(new SourceRange(block.ordinal(), block.markdownStart() + start, block.markdownStart() + end,
                    block.pdfPage(), block.docxPageHint(), block.pptxSlide(), block.xlsxSheet()));
        }

        private void flush() {
            if (ranges.isEmpty()) {
                return;
            }
            String text = body.toString();
            String input = prefix + text;
            String hash = HexFormat.of().formatHex(sha256().digest(input.getBytes(StandardCharsets.UTF_8)));
            int ordinal = chunks.size();
            chunks.add(new DocumentChunk(chunkId(scope, ordinal), ordinal, headings, text, input, hash, ranges));
            body.setLength(0);
            bodyPoints = 0;
            ranges.clear();
        }
    }
}
