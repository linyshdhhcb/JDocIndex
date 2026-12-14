package dev.docindex.pdf;

import dev.docindex.api.PdfBlankPageVerifier;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/** Positive blank-page evidence and optional two-column geometry in the parser JVM. */
public final class PdfBoxBlankPageVerifier implements PdfBlankPageVerifier {
    @Override
    public boolean renderPages(Path source, int count, java.util.List<Integer> pages, Path directory, PageReader reader)
            throws IOException {
        try (var pdf = Loader.loadPDF(source.toFile())) {
            if (pdf.isEncrypted() || pdf.getNumberOfPages() != count) throw new IOException("PDF count mismatch");
            var renderer = new org.apache.pdfbox.rendering.PDFRenderer(pdf);
            renderer.setSubsamplingAllowed(true);
            for (int number : pages) {
                var box = pdf.getPage(number - 1).getCropBox();
                float scale = Math.min(3f, 3200f / Math.max(box.getWidth(), box.getHeight()));
                if (!(scale > 0 && box.getWidth() > 0 && box.getHeight() > 0)) throw new IOException("Invalid page");
                var png = java.nio.file.Files.createTempFile(directory, "ocr-", ".png");
                try {
                    var image = renderer.renderImage(number - 1, scale, org.apache.pdfbox.rendering.ImageType.GRAY);
                    if (!javax.imageio.ImageIO.write(image, "png", png.toFile())) throw new IOException("PNG unavailable");
                    reader.read(number, png);
                } finally {
                    java.nio.file.Files.deleteIfExists(png);
                }
            }
            return true;
        }
    }

    @Override
    public String version() {
        return "pdfbox-3.0.5-empty1-columns2";
    }

    @Override
    public java.util.Map<Integer, java.util.List<Integer>> columnBreaks(Path snapshot, String markdown,
            dev.docindex.api.PdfPageCoverage pages) throws IOException {
        return PdfColumns.detect(snapshot, markdown, pages);
    }

    @Override
    public Set<Integer> confirmedBlankPages(Path snapshot, int expectedPages) throws IOException {
        try (var pdf = Loader.loadPDF(snapshot.toFile())) {
            if (pdf.isEncrypted() || pdf.getNumberOfPages() != expectedPages) {
                throw new IOException("Could not verify original PDF page count");
            }
            var pages = new HashSet<Integer>();
            int number = 0;
            for (var page : pdf.getPages()) {
                number++;
                var dictionary = page.getCOSObject();
                if (!dictionary.containsKey(COSName.CONTENTS) && !dictionary.containsKey(COSName.ANNOTS)
                        && !dictionary.containsKey(COSName.getPDFName("AA"))
                        && !dictionary.containsKey(COSName.getPDFName("PresSteps"))) {
                    pages.add(number);
                }
            }
            if (number != expectedPages) {
                throw new IOException("Incomplete PDF page tree");
            }
            return Set.copyOf(pages);
        }
    }
}
