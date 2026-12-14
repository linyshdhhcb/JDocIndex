package dev.docindex.pdf;

import dev.docindex.api.DocumentChunk.SourceRange;
import dev.docindex.api.InputSnapshot;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class PdfHighlightsTest {
    @Test void checksPageCoordinatesDuplicatesAndSnapshotIntegrity(@TempDir Path temp) throws Exception {
        var path = temp.resolve("input.pdf");
        String line = "flow target flow";
        try (var pdf = new PDDocument()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var out = new PDPageContentStream(pdf, page)) {
                out.beginText();
                out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                out.newLineAtOffset(40, 650);
                out.showText(line);
                out.endText();
            }
            pdf.save(path.toFile());
        }
        var snap = new InputSnapshot(path, "input.pdf", Files.size(path),
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
        var source = new SourceRange(0, 0, line.length(), 1);
        var boxes = PdfHighlights.locate(snap, line, source, "target");
        assertEquals(1, boxes.size());
        var box = boxes.getFirst();
        assertEquals(1, box.page());
        assertEquals(142, box.top() + box.height(), .1);
        assertTrue(box.left() > 60 && box.left() < 68 && box.width() > 25);
        assertTrue(PdfHighlights.locate(snap, line, source, "flow").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> PdfHighlights.locate(snap, line, source, "missing"));
        Files.write(path, new byte[(int) snap.sizeBytes()]);
        assertThrows(IOException.class, () -> PdfHighlights.locate(snap, line, source, "target"));
    }
}
