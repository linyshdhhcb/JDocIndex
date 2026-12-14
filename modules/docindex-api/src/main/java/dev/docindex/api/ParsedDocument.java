package dev.docindex.api;

import java.util.List;
import java.util.Objects;

/** Document IR whose block ranges refer to the parser's Markdown output. */
public record ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks, PdfPageCoverage pdfPageCoverage,
                             ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints,
                             PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets, DocumentStructure structure,
                             DocumentChunk.Scope scope, String parserProfile, String parserFingerprint) {
    public ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks, PdfPageCoverage pdfPageCoverage,
                          ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints,
                          PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets, DocumentStructure structure) {
        this(schemaVersion, input, blocks, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, xlsxSheets,
                structure, null, null, null);
    }

    public ParsedDocument withIdentity(DocumentChunk.Scope scope, String profile, String fingerprint) {
        return new ParsedDocument(SCHEMA_VERSION, input, blocks, pdfPageCoverage, diagnostics, docxPageHints,
                pptxSlideCoverage, xlsxSheets, structure, scope, profile, fingerprint);
    }

    public ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks, PdfPageCoverage pdfPageCoverage,
                             ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints,
                             PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets) {
        this(schemaVersion, input, blocks, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, xlsxSheets, null);
    }

    public ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks, PdfPageCoverage pdfPageCoverage,
            ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage) {
        this(schemaVersion, input, blocks, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, List.of());
    }

    public static final int SCHEMA_VERSION = 2;

    public ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks, PdfPageCoverage pdfPageCoverage,
                          ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints) {
        this(schemaVersion, input, blocks, pdfPageCoverage, diagnostics, docxPageHints, null);
    }

    public ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks) {
        this(schemaVersion, input, blocks, null);
    }

    public ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks, PdfPageCoverage pdfPageCoverage) {
        this(schemaVersion, input, blocks, pdfPageCoverage, ParserDiagnostics.EMPTY);
    }

    public ParsedDocument(int schemaVersion, InputSnapshot input, List<Block> blocks, PdfPageCoverage pdfPageCoverage,
                          ParserDiagnostics diagnostics) {
        this(schemaVersion, input, blocks, pdfPageCoverage, diagnostics, List.of());
    }

    public ParsedDocument {
        if ((parserProfile == null) != (parserFingerprint == null)
                || parserProfile != null && (parserProfile.isBlank() || !parserFingerprint.matches("[a-f0-9]{64}"))) {
            throw new IllegalArgumentException("Invalid parser identity");
        }
        if (schemaVersion != 1 && schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported document schema version");
        }
        Objects.requireNonNull(input, "input");
        blocks = List.copyOf(blocks);
        diagnostics = Objects.requireNonNullElse(diagnostics, ParserDiagnostics.EMPTY);
        docxPageHints = docxPageHints == null ? List.of() : List.copyOf(docxPageHints);
        xlsxSheets = xlsxSheets == null ? List.of() : List.copyOf(xlsxSheets);
        int previousEnd = 0;
        for (int ordinal = 0; ordinal < blocks.size(); ordinal++) {
            var block = blocks.get(ordinal);
            if (block.ordinal() != ordinal || block.markdownStart() < previousEnd) {
                throw new IllegalArgumentException("Document blocks must be ordered and non-overlapping");
            }
            previousEnd = block.markdownEnd();
        }
    }

    public enum Kind { HEADING, PARAGRAPH, CODE, LIST, QUOTE, FORMULA, TABLE, OTHER }

    /** Half-open UTF-16 range in the Markdown artifact, with the exact text at that range. */
    public record Block(int ordinal, Kind kind, List<String> headingPath, String rawContent,
                        int markdownStart, int markdownEnd, Integer pdfPage, Integer docxPageHint, Integer pptxSlide, XlsxSheet.Reference xlsxSheet) {
        public Block(int ordinal, Kind kind, List<String> headingPath, String rawContent,
                     int markdownStart, int markdownEnd, Integer pdfPage, Integer docxPageHint, Integer pptxSlide) {
            this(ordinal, kind, headingPath, rawContent, markdownStart, markdownEnd, pdfPage, docxPageHint, pptxSlide, null);
        }

        public Block(int ordinal, Kind kind, List<String> headingPath, String rawContent,
                     int markdownStart, int markdownEnd, Integer pdfPage, Integer docxPageHint) {
            this(ordinal, kind, headingPath, rawContent, markdownStart, markdownEnd, pdfPage, docxPageHint, null);
        }

        public Block(int ordinal, Kind kind, List<String> headingPath, String rawContent,
                     int markdownStart, int markdownEnd) {
            this(ordinal, kind, headingPath, rawContent, markdownStart, markdownEnd, null);
        }

        public Block(int ordinal, Kind kind, List<String> headingPath, String rawContent,
                     int markdownStart, int markdownEnd, Integer pdfPage) {
            this(ordinal, kind, headingPath, rawContent, markdownStart, markdownEnd, pdfPage, null);
        }

        public Block {
            Objects.requireNonNull(kind, "kind");
            headingPath = List.copyOf(headingPath);
            Objects.requireNonNull(rawContent, "rawContent");
            if (ordinal < 0 || markdownStart < 0 || markdownEnd <= markdownStart
                    || markdownEnd - markdownStart != rawContent.length()
                    || pdfPage != null && (pdfPage < 1 || docxPageHint != null)
                    || docxPageHint != null && docxPageHint < 1
                    || pptxSlide != null && (pptxSlide < 1 || pdfPage != null || docxPageHint != null)
                    || xlsxSheet != null && (pdfPage != null || docxPageHint != null || pptxSlide != null)) {
                throw new IllegalArgumentException("Invalid document block range");
            }
        }
    }
}
