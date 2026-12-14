package dev.docindex.parser.xberg;

import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.PdfBlankPageVerifier;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PdfPageCoverage.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

final class PdfRecovery {
    private PdfRecovery() {}
    @FunctionalInterface interface Ocr { String read(Path png) throws IOException; }

    static String failureCode(IOException error) {
        if (error instanceof dev.docindex.api.ParserInputException input)
            return input.reason().name();
        return "OCR_IO_ERROR";
    }

    static XbergTextExtractor.MarkdownExtraction recover(Path source, Path attempt, PdfPageCoverage coverage,
            String markdown, ParserDiagnostics diagnostics, Ocr ocr) throws IOException {
        if (coverage.pages().size() != coverage.expectedPages() || diagnostics.ocrFailureCount() != 0) return null;
        var missing = new ArrayList<Integer>();
        boolean anchored = false;
        for (var page : coverage.pages()) {
            if (page.state() == State.EMPTY_OR_UNEXTRACTED) missing.add(page.number());
            else if (page.markdownRange() != null) anchored = true;
            else if (page.state() != State.PROCESSED_EMPTY_CONFIRMED) return null;
        }
        if (!anchored || missing.isEmpty()) return null;
        var provider = ServiceLoader.load(PdfBlankPageVerifier.class).findFirst();
        if (provider.isEmpty()) return null;
        var cache = PageCache.open(source);
        var failures = new HashMap<Integer, String>();
        var recovered = new HashMap<Integer, String>();
        int[] bytes = {markdown.getBytes(java.nio.charset.StandardCharsets.UTF_8).length};
        if (!provider.get().renderPages(source, coverage.expectedPages(), missing, attempt, (number, png) -> {
            Ocr checked = image -> {
                try {
                    return ocr.read(image);
                } catch (IOException ex) {
                    failures.put(number, failureCode(ex));
                    return "";
                }
            };
            String text = cache == null ? checked.read(png).strip() : cache.read(number, png, checked);
            bytes[0] += text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 4;
            if (bytes[0] > 8388608) throw new IOException("Recovered PDF exceeds 8 MiB");
            recovered.put(number, text);
        })) return null;

        var out = new StringBuilder();
        var evidence = new ArrayList<Page>();
        var warnings = new ArrayList<>(diagnostics.warnings());
        int cursor = 0;
        for (var page : coverage.pages()) {
            var range = page.markdownRange();
            if (range != null) {
                int shift = out.length() - cursor;
                out.append(markdown, cursor, range.end());
                cursor = range.end();
                evidence.add(new Page(page.number(), page.state(),
                        new MarkdownRange(range.start() + shift, range.end() + shift)));
            } else if (page.state() == State.EMPTY_OR_UNEXTRACTED) {
                String text = recovered.get(page.number());
                if (text == null) throw new IOException("Missing OCR result");
                if (warnings.size() < ParserDiagnostics.MAX_ENTRIES)
                    warnings.add(new ParserDiagnostics.Warning("xberg-local", "Page " + page.number() + " OCR "
                            + (text.isEmpty() ? "unresolved " + failures.getOrDefault(page.number(), "NO_TEXT") : "recovered"), text.isEmpty()
                            ? ParserDiagnostics.Impact.INCOMPLETE_CONTENT : ParserDiagnostics.Impact.REVIEW, false));
                if (text.isEmpty()) evidence.add(page);
                else {
                    out.append("\n\n");
                    int start = out.length();
                    out.append(text);
                    evidence.add(new Page(page.number(), State.PROCESSED_NONEMPTY, new MarkdownRange(start, out.length())));
                    out.append("\n\n");
                }
            } else evidence.add(page);
        }
        out.append(markdown, cursor, markdown.length());
        // Native structure offsets refer to the unmodified text. Never publish stale coordinates.
        return new XbergTextExtractor.MarkdownExtraction(out.toString(),
                new PdfPageCoverage(coverage.expectedPages(), evidence),
                new ParserDiagnostics(diagnostics.warningCount() + missing.size(), warnings, 0, List.of()));
    }
}
