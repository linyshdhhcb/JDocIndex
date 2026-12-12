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
            if (text.contains("|") || text.contains("![") || text.contains("#") || text.contains("\r")) continue;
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
        List<Integer> offsets = new ArrayList<>();
        float firstLeft = -1, firstRight = -1;
        for (var positions : lines.values()) {
            positions.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
            String line = rows[offsets.size()];
            int cursor = 0, split = -1;
            float edge = -1;
            for (var glyph : positions) {
                float x = glyph.getXDirAdj();
                if (edge >= 0 && x - edge > width * .16f) {
                    if (split >= 0 || x < width * .4f || x > width * .7f || edge > width * .55f) return List.of();
                    float left = positions.getFirst().getXDirAdj();
                    if (offsets.isEmpty()) {
                        firstLeft = left;
                        firstRight = x;
                    }
                    if (Math.abs(firstLeft - left) > width * .03f || Math.abs(firstRight - x) > width * .03f) return List.of();
                    split = cursor;
                }
                while (cursor < line.length() && line.charAt(cursor) == ' ') cursor++;
                if (!line.startsWith(glyph.getUnicode(), cursor)) return List.of();
                cursor += glyph.getUnicode().length();
                edge = x + glyph.getWidthDirAdj();
            }
            if (cursor != line.length() || split <= 0 || split >= cursor - 1 || line.charAt(split) != ' ') return List.of();
            // Avoid turning short key/value pairs or numeric tables into paragraphs.
            if (!phrase(line.substring(0, split)) || !phrase(line.substring(split + 1))) return List.of();
            offsets.add(split);
        }
        return List.copyOf(offsets);
    }

    private static boolean phrase(String value) {
        return value.indexOf(' ') > 0 && value.chars().filter(Character::isLetter).count() >= 4;
    }
}
