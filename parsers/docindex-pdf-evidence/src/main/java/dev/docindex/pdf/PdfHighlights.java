package dev.docindex.pdf;

import dev.docindex.api.DocumentChunk.SourceRange;
import dev.docindex.api.InputSnapshot;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** On-demand evidence for unique horizontal PDF text. Coordinates are relative to the top-left crop box. */
public final class PdfHighlights {
    private PdfHighlights() {}

    public record Box(int page, float left, float top, float width, float height,
                      float pageWidth, float pageHeight) {}

    public static List<Box> locate(InputSnapshot snapshot, String markdown, SourceRange source, String phrase)
            throws IOException {
        if (source.pdfPage() == null || source.pdfPage() < 1 || source.markdownStart() < 0
                || source.markdownEnd() > markdown.length() || source.markdownStart() >= source.markdownEnd()
                || phrase.isBlank() || phrase.length() > 4096
                || !markdown.substring(source.markdownStart(), source.markdownEnd()).contains(phrase)) {
            throw new IllegalArgumentException("Expected a literal phrase inside a PDF source range");
        }
        if (snapshot.sizeBytes() > 50L * 1024 * 1024) throw new IOException("Highlight input exceeds 50 MiB");
        byte[] bytes;
        try (var input = Files.newInputStream(snapshot.path())) {
            bytes = input.readNBytes((int) snapshot.sizeBytes() + 1);
        }
        try {
            if (bytes.length != snapshot.sizeBytes() || !snapshot.sha256().equals(
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))) {
                throw new IOException("PDF snapshot changed");
            }
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        try (var pdf = Loader.loadPDF(bytes)) {
            int page = source.pdfPage();
            if (pdf.isEncrypted() || page > pdf.getNumberOfPages()) throw new IOException("Invalid PDF page");
            var original = pdf.getPage(page - 1);
            if (original.getRotation() != 0) return List.of();
            var crop = original.getCropBox();
            var reader = new Glyphs();
            reader.setStartPage(page);
            reader.setEndPage(page);
            reader.setSortByPosition(true);
            reader.writeText(pdf, Writer.nullWriter());
            return reader.find(page, compact(phrase), crop.getWidth(), crop.getHeight());
        }
    }

    private static final java.util.regex.Pattern SPACE = java.util.regex.Pattern.compile("(?U)\\s+");

    private static String compact(String s) {
        return SPACE.matcher(s).replaceAll("");
    }

    private static final class Glyphs extends PDFTextStripper {
        private final StringBuilder text = new StringBuilder();
        private final List<TextPosition> positions = new ArrayList<>();

        @Override
        protected void writeString(String ignored, List<TextPosition> glyphs) throws IOException {
            for (var glyph : glyphs) {
                String s = compact(glyph.getUnicode());
                if (text.length() + s.length() > 250000) throw new IOException("PDF page exceeds highlight budget");
                text.append(s);
                for (int i = 0; i < s.length(); i++) positions.add(glyph);
            }
        }

        List<Box> find(int page, String phrase, float width, float height) {
            int at = text.indexOf(phrase);
            if (phrase.isEmpty() || at < 0 || text.indexOf(phrase, at + 1) >= 0
                    || !Float.isFinite(width) || !Float.isFinite(height)) return List.of();
            var boxes = new ArrayList<Box>();
            for (int i = at; i < at + phrase.length(); i++) {
                var glyph = positions.get(i);
                if (i > at && positions.get(i - 1) == glyph) continue;
                float x = glyph.getXDirAdj(), y = glyph.getYDirAdj();
                float w = glyph.getWidthDirAdj(), h = glyph.getHeightDir();
                if (glyph.getDir() != 0 || !(w > 0 && h > 0 && x >= 0 && x + w <= width && y >= h && y <= height)) {
                    return List.of();
                }
                if (!boxes.isEmpty()) {
                    var prev = boxes.getLast();
                    float gap = x - prev.left() - prev.width();
                    if (Math.abs(y - prev.top() - prev.height()) < 1 && gap >= -1 && gap <= h) {
                        float top = Math.min(prev.top(), y - h);
                        boxes.set(boxes.size() - 1, new Box(page, prev.left(), top,
                                Math.max(prev.width(), x + w - prev.left()), Math.max(y, prev.top() + prev.height()) - top,
                                width, height));
                        continue;
                    }
                }
                boxes.add(new Box(page, x, y - h, w, h, width, height));
            }
            return List.copyOf(boxes);
        }
    }
}
