package dev.docindex.core.parser;

import dev.docindex.api.DocumentStructure;
import dev.docindex.api.DocxPageHint;
import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.api.XlsxSheet;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Worker side of the text parser protocol for one attempt. */
public final class TextParserWorker {
    private TextParserWorker() {
    }

    public static void run(Path attempt, Extractor extractor) throws IOException {
        runWithPageCoverage(attempt, snapshot -> new Content(extractor.extract(snapshot), null));
    }

    public static void runWithPageCoverage(Path attempt, PageExtractor extractor) throws IOException {
        var request = ParserFiles.read(attempt.resolve(ParserFiles.REQUEST), ParserFiles.REQUEST_LIMIT,
                ParserFiles.Request.class);
        if (request.version() != ParserFiles.VERSION || request.inputPath() == null) {
            throw new IOException("Unsupported or invalid parser request");
        }
        int limit = ParserFiles.requireResultLimit(request.maxResultBytes());
        Path input = Path.of(request.inputPath());
        ForkedTextParser.verifySnapshot(input, request.sizeBytes(), request.inputSha256());
        Content content = extractor.extract(input);
        if (content == null || content.markdown() == null || content.markdown().isBlank()) {
            throw new IOException("Parser worker extracted no document text");
        }
        ParserFiles.write(attempt.resolve(ParserFiles.RESULT), limit,
                new ParserFiles.Response(ParserFiles.VERSION, request.inputSha256(), content.markdown(),
                        content.pdfPageCoverage(), content.diagnostics(), content.docxPageHints(), content.pptxSlideCoverage(), content.xlsxSheets(), content.structure(),
                        columnBreaks(input, content)));
    }

    private static java.util.Map<Integer, List<Integer>> columnBreaks(Path input, Content content) {
        if (content.pdfPageCoverage() == null) return java.util.Map.of();
        var provider = java.util.ServiceLoader.load(dev.docindex.api.PdfBlankPageVerifier.class).findFirst();
        if (provider.isEmpty()) return java.util.Map.of();
        try {
            return provider.get().columnBreaks(input, content.markdown(), content.pdfPageCoverage());
        } catch (IOException unavailable) {
            // Optional geometry must not replace or invalidate otherwise usable Xberg evidence.
            return java.util.Map.of();
        }
    }

    @FunctionalInterface
    public interface Extractor {
        String extract(Path snapshot) throws IOException;
    }

    @FunctionalInterface
    public interface PageExtractor {
        Content extract(Path snapshot) throws IOException;
    }

    public record Content(String markdown, PdfPageCoverage pdfPageCoverage, ParserDiagnostics diagnostics,
                          List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets, DocumentStructure structure) {
        public Content(String markdown, PdfPageCoverage pdfPageCoverage, ParserDiagnostics diagnostics,
                          List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets) {
            this(markdown, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, xlsxSheets, null);
        }

        public Content(String markdown, PdfPageCoverage pdfPageCoverage,
                ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage) {
            this(markdown, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, List.of());
        }

        public Content(String markdown, PdfPageCoverage pdfPageCoverage,
                ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints) {
            this(markdown, pdfPageCoverage, diagnostics, docxPageHints, null);
        }

        public Content(String markdown, PdfPageCoverage pdfPageCoverage) {
            this(markdown, pdfPageCoverage, ParserDiagnostics.EMPTY);
        }

        public Content(String markdown, PdfPageCoverage pdfPageCoverage, ParserDiagnostics diagnostics) {
            this(markdown, pdfPageCoverage, diagnostics, List.of());
        }
    }
}
