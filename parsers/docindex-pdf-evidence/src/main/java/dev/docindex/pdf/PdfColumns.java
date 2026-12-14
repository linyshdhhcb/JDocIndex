package dev.docindex.pdf;

import dev.docindex.api.PdfPageCoverage;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Conservative geometry hints only. PDFBox never supplies replacement text. */
final class PdfColumns extends PDFTextStripper {
    private final Map<Integer, String[]> candidates = new HashMap<>();
    private final Map<Integer, List<Integer>> splits = new HashMap<>();
    private final TreeMap<Integer, List<TextPosition>> lines = new TreeMap<>();
    private int glyphs;

    static Map<Integer, List<Integer>> detect(Path input, String markdown, PdfPageCoverage coverage) throws IOException {
        var reader = new PdfColumns();
        for (var page : coverage.pages()) {
            var range = page.markdownRange();
            if (range == null || range.end() > markdown.length() || range.end() - range.start() > 32000) continue;
            String text = markdown.substring(range.start(), range.end());
            if (text.contains("|") || text.contains("![") || text.contains("\r")) continue;
            var rows = text.lines().filter(line -> !line.isBlank()).toArray(String[]::new);
            if (rows.length >= 2 && rows.length <= 200) reader.candidates.put(page.number(), rows);
        }
        if (!reader.candidates.isEmpty()) {
            try (var pdf = Loader.loadPDF(input.toFile())) {
                if (!pdf.isEncrypted() && pdf.getNumberOfPages() == coverage.expectedPages()) {
                    reader.writeText(pdf, Writer.nullWriter());
                }
            }
        }
        return Map.copyOf(reader.splits);
    }

    @Override
    public void processPage(PDPage page) throws IOException {
        int number = getCurrentPageNo();
        if (!candidates.containsKey(number) || page.getRotation() != 0) return;
        lines.clear();
        glyphs = 0;
        super.processPage(page);
        var rows = candidates.get(number);
        if (glyphs > 32000 || lines.size() != rows.length) return;
        float width = page.getCropBox().getWidth();
        if (!Float.isFinite(width) || width <= 0) return;
        var breaks = alignedRows(rows, width);
        if (!breaks.isEmpty()) splits.put(number, breaks);
    }

    @Override
    protected void processTextPosition(TextPosition glyph) {
        if (++glyphs > 32000) return;
        var value = glyph.getUnicode();
        if (value == null || glyph.getDir() != 0) {
            glyphs = 32001;
        } else if (!value.isBlank()) {
            lines.computeIfAbsent(Math.round(glyph.getYDirAdj() / 2), key -> new ArrayList<>()).add(glyph);
        }
    }

    private List<Integer> alignedRows(String[] rows, float width) {
        var offsets = new ArrayList<Integer>();
        List<Float> anchors = null;
        int start = -1, row = 0, count = 0;
        for (var positions : lines.values()) {
            positions.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
            String line = rows[row++];
            if (line.matches("^#{1,6} +.*")) continue;
            var cuts = new ArrayList<Integer>();
            var starts = new ArrayList<Float>();
            starts.add(positions.getFirst().getXDirAdj());
            int cursor = 0;
            float edge = -1;
            for (var glyph : positions) {
                float x = glyph.getXDirAdj();
                if (!Float.isFinite(x)) return List.of();
                if (edge >= 0 && x - edge > width * .12f) {
                    if (cuts.size() == 2 || cursor >= line.length() || line.charAt(cursor) != ' ') return List.of();
                    cuts.add(cursor);
                    starts.add(x);
                }
                while (cursor < line.length() && line.charAt(cursor) == ' ') cursor++;
                if (!line.startsWith(glyph.getUnicode(), cursor)) return List.of();
                cursor += glyph.getUnicode().length();
                edge = x + glyph.getWidthDirAdj();
            }
            if (cursor != line.length()) return List.of();
            if (cuts.isEmpty()) continue;
            if (starts.size() == 2 && (starts.get(1) < width * .4f || starts.get(1) > width * .7f)) return List.of();
            if (starts.size() == 3 && (starts.get(1) < width * .25f || starts.get(1) > width * .48f
                    || starts.get(2) < width * .57f || starts.get(2) > width * .85f)) return List.of();
            if (anchors == null) {
                start = row - 1;
                anchors = starts;
            }
            if (row - 1 != start + count || starts.size() != anchors.size()) return List.of();
            for (int i = 0; i < starts.size(); i++) {
                if (Math.abs(starts.get(i) - anchors.get(i)) > width * .03f) return List.of();
                int from = i == 0 ? 0 : cuts.get(i - 1) + 1;
                int to = i == cuts.size() ? line.length() : cuts.get(i);
                if (!phrase(line.substring(from, to))) return List.of();
            }
            offsets.addAll(cuts);
            count++;
        }
        if (count < 2) return List.of();
        var hints = new ArrayList<>(List.of(-anchors.size(), start, count));
        hints.addAll(offsets);
        return List.copyOf(hints);
    }

    private static boolean phrase(String value) {
        return value.indexOf(' ') > 0 && value.chars().filter(Character::isLetter).count() >= 4
                || value.codePoints().filter(Character::isIdeographic).count() >= 6;
    }
}
