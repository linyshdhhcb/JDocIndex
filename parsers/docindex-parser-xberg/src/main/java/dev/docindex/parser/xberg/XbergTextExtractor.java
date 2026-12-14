package dev.docindex.parser.xberg;

import dev.docindex.api.DocumentStructure;
import dev.docindex.api.DocxPageHint;
import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.ParserInputException;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.api.XlsxSheet;
import io.xberg.ContentFilterConfig;
import io.xberg.ImageExtractionConfig;
import io.xberg.ImagePreprocessingConfig;
import io.xberg.TesseractConfig;
import io.xberg.SecurityLimits;
import io.xberg.ExtractInput;
import io.xberg.ExtractInputKind;
import io.xberg.ExtractedDocument;
import io.xberg.ExtractionConfig;
import io.xberg.OcrConfig;
import io.xberg.OcrPipelineConfig;
import io.xberg.OcrPipelineStage;
import io.xberg.OutputFormat;
import io.xberg.PageConfig;
import io.xberg.Xberg;
import io.xberg.XbergRsException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Extracts the text of a single local snapshot using the Xberg Java binding.
 */
public final class XbergTextExtractor {

    public String extract(Path snapshot) throws IOException {
        return extract(snapshot, ExtractionConfig.builder().build(), false).content();
    }

    public String extractMarkdown(Path snapshot) throws IOException {
        return extractMarkdown(snapshot, null);
    }

    public String extractMarkdown(Path snapshot, Path tessdata, List<String> languages) throws IOException {
        return extractMarkdown(snapshot, localOcr(tessdata, languages));
    }

    private String extractMarkdown(Path snapshot, OcrConfig ocr) throws IOException {
        var config = ExtractionConfig.builder().withOutputFormat(new OutputFormat.Markdown());
        if (ocr != null) {
            config.withOcr(ocr);
        }
        var pages = PageConfig.builder().withExtractPages(true).build();
        String name = snapshot.getFileName().toString().toLowerCase(Locale.ROOT);
        boolean requestedPages = name.endsWith(".pptx") || name.endsWith(".xlsx");
        if (requestedPages) {
            config.withPages(pages);
        }
        var document = extract(snapshot, config.build(), false);
        if (!XbergPptxSlides.isPresentation(document) && !XlsxSheetCoverageCheck.isWorkbook(document)) {
            return document.content();
        }
        if (!requestedPages) {
            document = extract(snapshot, config.withPages(pages).build(), false);
        }
        if (XlsxSheetCoverageCheck.isWorkbook(document)) {
            var issue = XlsxSheetCoverageCheck.check(snapshot, document).warning();
            if (issue.isPresent()) {
                throw new IOException(issue.get().message());
            }
            return document.content();
        }
        var result = XbergPptxSlides.map(snapshot, document).inPresentationOrder(document.content());
        if (!result.coverage().bodyCoverageComplete()) {
            throw new IOException("Could not verify PPTX presentation order and coverage");
        }
        return result.text();
    }

    /** Returns the native Markdown and ranges in that artifact for offline review and projection. */
    public MarkdownExtraction extractWithPageCoverage(Path snapshot) throws IOException {
        return extractWithPageCoverage(snapshot, null, List.of());
    }

    public MarkdownExtraction extractWithPageCoverage(Path snapshot, Path tessdata, List<String> languages)
            throws IOException {
        return extractWithPageCoverage(snapshot, tessdata, languages, null);
    }

    public MarkdownExtraction extractWithPageCoverage(Path snapshot, Path tessdata, List<String> languages,
                                                       Path attempt) throws IOException {
        ExtractedDocument document = null;
        String fallback = null;
        if (tessdata != null && snapshot.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            // Preserve the text layer when every page is accounted for and no image needs OCR.
            // Empty scans and mixed pages still use the configured local OCR pipeline.
            try {
                var candidate = extract(snapshot, markdownConfig(null, List.of(), false), true);
                var pages = XbergPdfPages.map(snapshot, candidate);
                fallback = pages == null || pages.pages().stream().anyMatch(p -> p.markdownRange() == null)
                        ? "Missing PDF text coverage" : "Mixed PDF image content";
                if (attempt != null && pages != null) {
                    var result = PdfRecovery.recover(snapshot, attempt, pages, candidate.content(),
                            XbergDiagnostics.map(candidate, java.util.Optional.empty()), png -> {
                                try {
                                    return extract(png, markdownConfig(tessdata, languages, true), false).content();
                                } catch (EmptyTextException empty) {
                                    return "";
                                }
                            });
                    if (result != null) {
                        // Native page labels are observations, never offsets into recovered Markdown.
                        var original = XbergStructure.map(snapshot, candidate, null);
                        var nodes = new java.util.ArrayList<DocumentStructure.Node>();
                        for (var node : original.nodes()) {
                            nodes.add(new DocumentStructure.Node(node.id(), node.type(), node.parent(), node.children(),
                                    node.text(), node.nativePage(), node.nativePageEnd(), node.headingLevel(),
                                    node.grid(), null));
                        }
                        for (var page : result.pdfPageCoverage().pages()) {
                            var range = page.markdownRange();
                            if (range != null && pages.pages().get(page.number() - 1).markdownRange() == null) {
                                nodes.add(new DocumentStructure.Node("ocr-page-" + page.number(), "ocr-page",
                                        null, List.of(), result.markdown().substring(range.start(), range.end()),
                                        page.number(), page.number(), null, null, null));
                            }
                        }
                        var meta = original.metadata();
                        var merged = new DocumentStructure(original.mimeType(), original.parser(),
                                meta == null ? new DocumentStructure.Metadata(null, List.of(), null, true)
                                        : new DocumentStructure.Metadata(meta.title(), meta.authors(), meta.language(), true),
                                nodes, original.tables(), original.formulas(), original.attachmentCount(),
                                original.resources(), null);
                        return new MarkdownExtraction(result.markdown(), result.pdfPageCoverage(), result.diagnostics(),
                                List.of(), null, List.of(), merged);
                    }
                }
                if (pages != null && pages.expectedPages() > 0 && pages.pages().size() == pages.expectedPages()
                        && pages.pages().stream().allMatch(p -> p.state() == PdfPageCoverage.State.PROCESSED_NONEMPTY
                                && p.markdownRange() != null)
                        && (candidate.images() == null || candidate.images().isEmpty())) {
                    document = candidate;
                    fallback = null;
                }
            } catch (EmptyTextException scan) {
                fallback = "Empty PDF text layer";
            }
        }
        if (document == null) {
            boolean scan = tessdata != null && snapshot.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf");
            document = extract(snapshot, markdownConfig(tessdata, languages, scan), true);
            if (scan && document.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8 * 1024 * 1024) {
                throw new IOException("PDF Markdown exceeds the 8 MiB content limit");
            }
        }
        var text = recoverPlainText(snapshot, document.content());
        if (text != null) return text;
        var result = mapDocument(snapshot, attempt, document);
        if (fallback == null) return result;
        var diagnostics = result.diagnostics();
        var warnings = new java.util.ArrayList<>(diagnostics.warnings());
        if (warnings.size() < ParserDiagnostics.MAX_ENTRIES)
            warnings.add(new ParserDiagnostics.Warning("xberg-fallback", fallback + ": full PDF OCR",
                    ParserDiagnostics.Impact.REVIEW, false));
        return new MarkdownExtraction(result.markdown(), result.pdfPageCoverage(),
                new ParserDiagnostics(diagnostics.warningCount() + 1, warnings,
                        diagnostics.ocrFailureCount(), diagnostics.ocrFailures()),
                result.docxPageHints(), result.pptxSlideCoverage(), result.xlsxSheets(), result.structure());
    }

    // A successful native parse can still drop an identifier or replace non-ASCII text.
    static MarkdownExtraction recoverPlainText(Path snapshot, String markdown) throws IOException {
        String name = snapshot.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!(name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".csv") || name.endsWith(".tsv")))
            return null;
        final int limit = 1 << 20;
        if (Files.size(snapshot) > limit) return null;
        String original;
        try (var in = Files.newInputStream(snapshot, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(limit + 1);
            if (bytes.length > limit) return null;
            original = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException invalid) {
            return null;
        }
        if (original.startsWith("\uFEFF")) original = original.substring(1);
        if (original.isBlank() || original.equals(markdown) || original.chars().anyMatch(ch ->
                Character.isISOControl(ch) && ch != '\n' && ch != '\r' && ch != '\t')) return null;
        String reason;
        if (markdown.indexOf('\uFFFD') >= 0 && original.indexOf('\uFFFD') < 0) {
            reason = "unexpected replacement character";
        } else if (markdown.codePoints().filter(Character::isLetterOrDigit).count() * 4
                < original.codePoints().filter(Character::isLetterOrDigit).count() * 3) {
            reason = "substantial text loss";
        } else {
            // Comparing digit sequences is linear even for a large table of repeated values.
            String digits = original.replaceAll("[^0-9]+", "");
            if (digits.isEmpty() || digits.equals(markdown.replaceAll("[^0-9]+", ""))) return null;
            reason = "numeric content changed";
        }
        var warning = new ParserDiagnostics.Warning("xberg-fallback", reason + ": strict UTF-8 snapshot",
                ParserDiagnostics.Impact.REVIEW, false);
        return new MarkdownExtraction(original, null, new ParserDiagnostics(1, List.of(warning), 0, List.of()));
    }

    private static ExtractionConfig markdownConfig(Path tessdata, List<String> languages, boolean scan) {
        // Xberg also charges rasterized OCR images against maxContentSize.
        long workspaceBytes = (scan ? 16L : 8L) * 1024 * 1024;
        var config = ExtractionConfig.builder().withOutputFormat(new OutputFormat.Markdown())
                .withImages(ImageExtractionConfig.builder().withExtractImages(true)
                        .withRunOcrOnImages(false).withIncludePageRasters(false).withMaxImagesPerPage(256).build())
                .withIncludeDocumentStructure(true)
                .withContentFilter(ContentFilterConfig.builder().withIncludeFootnotes(true)
                        .withIncludeHeaders(true).withIncludeFooters(true).withStripRepeatingText(false).build())
                .withSecurityLimits(SecurityLimits.builder().withMaxPages(2000).withMaxTableCells(250_000L)
                        .withMaxContentSize(workspaceBytes).build())
                .withPages(PageConfig.builder().withExtractPages(true).build());
        if (tessdata == null) {
            config.withDisableOcr(true);
        } else {
            config.withOcr(localOcr(tessdata, languages));
        }
        return config.build();
    }

    private static MarkdownExtraction mapDocument(Path snapshot, Path attempt, ExtractedDocument document)
            throws IOException {
        var workbook = XlsxSheetCoverageCheck.check(snapshot, document);
        var diagnostics = XbergDiagnostics.map(document, workbook.warning());
        return new MarkdownExtraction(document.content(), XbergPdfPages.map(snapshot, document), diagnostics,
                XbergDocxPages.map(document), XbergPptxSlides.map(snapshot, document), workbook.sheets(), XbergStructure.map(snapshot, document,
                        attempt == null ? null : XbergResources.write(document, attempt)));
    }

    /** Forces a real native call in the isolated process without opening a user document. */
    public static boolean probe(boolean requireOcr) throws IOException {
        try {
            if (Xberg.listSupportedFormats().isEmpty()) {
                throw new IOException("Xberg has no registered formats");
            }
            return !requireOcr || Xberg.listOcrBackends().contains("tesseract");
        } catch (XbergRsException failure) {
            throw new IOException("Xberg native probe failed", failure);
        }
    }

    private static OcrConfig localOcr(Path tessdata, List<String> languages) {
        var preprocessing = ImagePreprocessingConfig.builder().withDeskew(true).withAutoRotate(false).build();
        var settings = TesseractConfig.builder().withPreprocessing(preprocessing).withUseCache(false).build();
        var tesseract = OcrPipelineStage.builder().withBackend("tesseract").withTesseractConfig(settings).build();
        var pipeline = OcrPipelineConfig.builder().withStages(List.of(tesseract)).build();
        return OcrConfig.builder().withBackend("tesseract").withTessdataPath(tessdata).withLanguage(languages)
                .withTesseractConfig(settings).withPipeline(pipeline).build();
    }

    private static final class EmptyTextException extends IOException {
        EmptyTextException(Path path) { super("Xberg returned empty text for " + path.getFileName()); }
    }

    private ExtractedDocument extract(Path snapshot, ExtractionConfig config, boolean retainPartialText) throws IOException {
        Path localFile = snapshot.toRealPath();
        if (!Files.isRegularFile(localFile)) {
            throw new IOException("The document snapshot must be a regular file: " + localFile);
        }

        ExtractInput input = ExtractInput.builder()
                .withKind(ExtractInputKind.URI)
                .withUri(localFile.toString())
                .build();
        List<ExtractedDocument> documents;
        try {
            documents = Xberg.extract(input, config).results();
        } catch (io.xberg.ParsingException exception) {
            // The 1.5.4 binding uses the same exception type for locked and malformed PDFs.
            boolean locked = String.valueOf(exception.getMessage())
                    .startsWith("Parsing error: PDF is encrypted and requires a password");
            throw new ParserInputException(locked ? ParserInputException.Reason.PDF_PASSWORD_REQUIRED
                    : ParserInputException.Reason.DOCUMENT_PARSE_FAILED, exception);
        } catch (XbergRsException exception) {
            throw new IOException("Xberg could not extract text from " + localFile.getFileName(), exception);
        }

        if (documents == null || documents.size() != 1 || documents.getFirst() == null) {
            throw new IOException("Xberg did not return one document for " + localFile.getFileName());
        }
        var document = documents.getFirst();
        if (!retainPartialText && document.ocrPageFailures() != null && !document.ocrPageFailures().isEmpty()) {
            throw new IOException("Xberg reported OCR failures on " + document.ocrPageFailures().size() + " page(s)");
        }
        String content = document.content();
        if (content == null || content.isBlank()) {
            throw new EmptyTextException(localFile);
        }
        return document;
    }

    public record MarkdownExtraction(String markdown, PdfPageCoverage pdfPageCoverage, ParserDiagnostics diagnostics,
                                     List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets, DocumentStructure structure) {
        public MarkdownExtraction(String markdown, PdfPageCoverage pdfPageCoverage, ParserDiagnostics diagnostics,
                                     List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets) {
            this(markdown, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, xlsxSheets, null);
        }

        public MarkdownExtraction(String markdown, PdfPageCoverage pdfPageCoverage,
                ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage) {
            this(markdown, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, List.of());
        }

        public MarkdownExtraction(String markdown, PdfPageCoverage pdfPageCoverage,
                ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints) {
            this(markdown, pdfPageCoverage, diagnostics, docxPageHints, null);
        }

        public MarkdownExtraction(String markdown, PdfPageCoverage pdfPageCoverage) {
            this(markdown, pdfPageCoverage, ParserDiagnostics.EMPTY);
        }

        public MarkdownExtraction(String markdown, PdfPageCoverage pdfPageCoverage, ParserDiagnostics diagnostics) {
            this(markdown, pdfPageCoverage, diagnostics, List.of());
        }
    }
}
