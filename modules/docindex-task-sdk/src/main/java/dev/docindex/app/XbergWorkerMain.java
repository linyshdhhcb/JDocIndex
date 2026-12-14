package dev.docindex.app;
import dev.docindex.app.jdbc.OcrProfile;

import dev.docindex.api.ParserInputException;
import dev.docindex.core.parser.TextParserWorker;
import dev.docindex.core.parser.ParserWorkerException;
import dev.docindex.parser.xberg.XbergTextExtractor;

import java.io.IOException;
import java.nio.file.Path;

/** One-shot Xberg worker. Its working directory contains the parser request. */
public final class XbergWorkerMain {
    private XbergWorkerMain() {
    }

    public static void main(String[] args) throws IOException {
        try {
            execute(args);
        } catch (ParserInputException failure) {
            System.exit(ParserWorkerException.exitCode(failure.reason()));
        } catch (LinkageError failure) {
            System.exit(ParserWorkerException.NATIVE_LOAD_FAILED);
        }
    }

    private static void execute(String[] args) throws IOException {
        Path attempt = Path.of("").toAbsolutePath();
        var extractor = new XbergTextExtractor();
        var profile = ocrProfile(args);
        String requested = System.getProperty("docindex.xlsx.provider");
        var excel = requested == null ? null : dev.docindex.app.jdbc.IndexPipeline.excelReader();
        if (excel != null && !requested.equals(excel.version())) {
            throw new IOException("Excel evidence provider changed after configuring the parser");
        }
        if (Boolean.getBoolean("docindex.parser.probe")) {
            if (!XbergTextExtractor.probe(profile.enabled())) {
                throw new ParserInputException(ParserInputException.Reason.OCR_NOT_CONFIGURED, null);
            }
            return;
        }
        TextParserWorker.runWithPageCoverage(attempt, source -> {
            String name = source.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
            if (!profile.enabled() && (name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg"))) {
                throw new ParserInputException(ParserInputException.Reason.OCR_NOT_CONFIGURED, null);
            }
            var extraction = extractor.extractWithPageCoverage(source, profile.tessdata(), profile.languages(), attempt);
            if (profile.enabled() && !OcrProfile.load(profile.tessdata(), args[2]).digest().equals(profile.digest())) {
                throw new IOException("OCR language data changed during parsing");
            }
            var sheets = extraction.xlsxSheets();
            if (excel != null && !sheets.isEmpty()) {
                sheets = excel.enrich(source, extraction.markdown(), sheets);
            }
            return new TextParserWorker.Content(extraction.markdown(), extraction.pdfPageCoverage(),
                    extraction.diagnostics(), extraction.docxPageHints(), extraction.pptxSlideCoverage(), sheets, extraction.structure());
        });
    }

    private static OcrProfile ocrProfile(String[] args) throws IOException {
        if (args.length == 0) {
            return OcrProfile.disabled();
        }
        if (args.length != 4 || !args[0].equals("--ocr")) {
            throw new IllegalArgumentException("Set the working directory to the parser attempt");
        }
        var profile = OcrProfile.load(Path.of(args[1]), args[2]);
        if (!profile.digest().equals(args[3])) {
            throw new IOException("OCR language data changed after configuring the parser");
        }
        return profile;
    }
}
