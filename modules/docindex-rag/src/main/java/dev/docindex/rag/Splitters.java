package dev.docindex.rag;

import dev.docindex.rag.ChunkStrategy.Span;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Budgets count Unicode code points. Ranges always refer to the original string. */
public final class Splitters {
    private static final List<String> BREAKS = List.of("\n\n", "\n", "。！？.!?；;", " \t，,");
    private static final Pattern LINE = Pattern.compile("(?m)^ {0,3}(#{1,6}(?=\\s|$)|\u0060{3,}|~{3,})[^\\n]*");
    private Splitters() {}

    public static ChunkStrategy recursive(int limit) {
        positive(limit);
        return text -> {
            List<Span> chunks = new ArrayList<>();
            cut(text, 0, text.length(), limit, chunks);
            return chunks;
        };
    }

    private static boolean numericSeparator(String text, int i) {
        return i > 0 && i + 1 < text.length() && ".,，．".indexOf(text.charAt(i)) >= 0
                && Character.isDigit(text.charAt(i - 1)) && Character.isDigit(text.charAt(i + 1));
    }

    private static boolean numeric(String text, int i) {
        return Character.isDigit(text.charAt(i)) || numericSeparator(text, i);
    }

    private static int breakpoint(String text, int from, int until, int level) {
        if (level == BREAKS.size()) {
            int p = until;
            if (numeric(text, p)) while (p > from && numeric(text, p - 1)) p--;
            return p == from ? until : p;
        }
        for (int p = until; p > from; p--) {
            if (numericSeparator(text, p - 1)) continue;
            if (level == 0 ? p - from >= 2 && text.startsWith("\n\n", p - 2)
                    : BREAKS.get(level).indexOf(text.charAt(p - 1)) >= 0) return p;
        }
        return breakpoint(text, from, until, level + 1);
    }

    private static void cut(String text, int start, int end, int limit, List<Span> chunks) {
        while (start < end) {
            int pos = start;
            for (int i = 0; pos < end && i < limit; i++) pos += Character.charCount(text.codePointAt(pos));
            if (pos < end) pos = breakpoint(text, start, pos, 0);
            if (!text.substring(start, pos).isBlank()) chunks.add(new Span(start, pos));
            start = pos;
        }
    }

    /** ATX headings outside backtick and tilde fences begin new sections. */
    public static ChunkStrategy structured(int limit) {
        positive(limit);
        return text -> {
            var spans = new ArrayList<Span>();
            var lines = LINE.matcher(text);
            int start = 0;
            String fence = null;
            while (lines.find()) {
                String mark = lines.group(1);
                if (fence != null) {
                    if (mark.startsWith(fence) && text.substring(lines.end(1), lines.end()).isBlank()) fence = null;
                } else if (mark.charAt(0) != '#') {
                    fence = mark;
                } else {
                    cut(text, start, lines.start(), limit, spans);
                    start = lines.start();
                }
            }
            cut(text, start, text.length(), limit, spans);
            return spans;
        };
    }

    public static ChunkStrategy parentChild(ChunkStrategy parents, ChunkStrategy children) {
        return text -> {
            var result = new ArrayList<Span>();
            for (Span parent : ChunkStrategy.checked(parents, text)) {
                for (Span child : ChunkStrategy.checked(children, parent.text(text))) {
                    result.add(new Span(parent.start() + child.start(), parent.start() + child.end(),
                            parent.start(), parent.end()));
                }
            }
            return result;
        };
    }

    /** Split on cosine discontinuities, retaining at most one batch of sentence vectors. */
    public static ChunkStrategy semantic(EmbeddingModel model, int limit, double minSimilarity) {
        positive(limit);
        if (!(minSimilarity >= -1 && minSimilarity <= 1)) throw new IllegalArgumentException("cosine threshold");
        return text -> semanticChunks(text, model, limit, minSimilarity);
    }

    private static List<Span> semanticChunks(String text, EmbeddingModel model, int limit, double threshold)
            throws IOException, InterruptedException {
        var units = new ArrayList<Span>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (!numericSeparator(text, i) && "。！？.!?\n".indexOf(text.charAt(i)) >= 0) {
                cut(text, start, i + 1, limit, units);
                start = i + 1;
            }
        }
        cut(text, start, text.length(), limit, units);
        var result = new ArrayList<Span>();
        List<Float> previous = null;
        int end = 0, size = 0;
        for (int i = 0; i < units.size(); i += model.batchSize()) {
            var batch = units.subList(i, Math.min(i + model.batchSize(), units.size()));
            var vectors = model.embed(batch.stream().map(s -> s.text(text)).toList());
            for (int j = 0; j < batch.size(); j++) {
                var unit = batch.get(j);
                var vector = vectors.get(j);
                int added = text.codePointCount(end, unit.end());
                if (previous != null && (added > limit - size || EmbeddingModel.cosine(previous, vector) < threshold)) {
                    result.add(new Span(start, end));
                    size = 0;
                }
                if (size == 0) {
                    start = unit.start();
                    added = text.codePointCount(start, unit.end());
                }
                size += added;
                end = unit.end();
                previous = vector;
            }
        }
        if (previous != null) result.add(new Span(start, end));
        return result;
    }

    private static void positive(int limit) {
        if (limit < 1) throw new IllegalArgumentException("positive chunk limit required");
    }
}
