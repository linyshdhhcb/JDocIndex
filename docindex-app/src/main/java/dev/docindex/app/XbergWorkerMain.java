package dev.docindex.app;

import dev.docindex.core.parser.TextParserWorker;
import dev.docindex.parser.xberg.XbergTextExtractor;

import java.io.IOException;
import java.nio.file.Path;

/** One-shot Xberg worker. Its working directory contains the parser request. */
public final class XbergWorkerMain {
    private XbergWorkerMain() {
    }

    public static void main(String[] args) throws IOException {
        Path attempt = Path.of("").toAbsolutePath();
        var extractor = new XbergTextExtractor();
        if (args.length == 0) {
            TextParserWorker.runWithPageCoverage(attempt, source -> {
                var extraction = extractor.extractWithPageCoverage(source);
                return new TextParserWorker.Content(extraction.markdown(), extraction.pdfPageCoverage(),
                        extraction.diagnostics(), extraction.docxPageHints(), extraction.pptxSlideCoverage(), extraction.xlsxSheets());
            });
            return;
        }
        if (args.length != 4 || !args[0].equals("--ocr")) {
            throw new IllegalArgumentException("Set the working directory to the parser attempt");
        }
        var profile = OcrProfile.load(Path.of(args[1]), args[2]);
        if (!profile.digest().equals(args[3])) {
            throw new IOException("OCR language data changed after configuring the parser");
        }
        TextParserWorker.runWithPageCoverage(attempt, source -> {
            var extraction = extractor.extractWithPageCoverage(source, profile.tessdata(), profile.languages());
            if (!OcrProfile.load(profile.tessdata(), args[2]).digest().equals(profile.digest())) {
                throw new IOException("OCR language data changed during parsing");
            }
            return new TextParserWorker.Content(extraction.markdown(), extraction.pdfPageCoverage(),
                    extraction.diagnostics(), extraction.docxPageHints(), extraction.pptxSlideCoverage(), extraction.xlsxSheets());
        });
    }
}
