package dev.docindex.app;

import dev.docindex.api.WorkbookEvidenceReader;
import dev.docindex.api.PdfBlankPageVerifier;

import java.io.IOException;
import java.util.ServiceLoader;
import java.util.Objects;

/** Content-affecting settings shared by local processing, ingest identity and the worker. */
record IndexPipeline(OcrProfile ocr, int maxChunkCodePoints, String excelProvider) {
    IndexPipeline(OcrProfile ocr, int maxChunkCodePoints) {
        this(ocr, maxChunkCodePoints, null);
    }

    static final int DEFAULT_CHUNK_CODE_POINTS = 2048;
    static final IndexPipeline DEFAULT = new IndexPipeline(OcrProfile.disabled(), DEFAULT_CHUNK_CODE_POINTS);
    private static final String BUDGET_ENV = "DOCINDEX_CHUNK_MAX_CODE_POINTS";

    IndexPipeline {
        Objects.requireNonNull(ocr);
        if (maxChunkCodePoints < 1) {
            throw new IllegalArgumentException(BUDGET_ENV + " must be a positive integer");
        }
    }

    static IndexPipeline fromEnvironment() throws IOException {
        var pipeline = configured(OcrProfile.fromEnvironment(), System.getenv(BUDGET_ENV));
        return switch (System.getenv().getOrDefault("DOCINDEX_XLSX_CELLS", "false")) {
            case "false" -> pipeline;
            case "true" -> new IndexPipeline(pipeline.ocr(), pipeline.maxChunkCodePoints(), excelReader().version());
            default -> throw new IllegalArgumentException("DOCINDEX_XLSX_CELLS must be true or false");
        };
    }

    static WorkbookEvidenceReader excelReader() {
        return ServiceLoader.load(WorkbookEvidenceReader.class).findFirst().orElseThrow(() ->
                new IllegalArgumentException("DOCINDEX_XLSX_CELLS requires docindex-parser-office on the classpath"));
    }

    static IndexPipeline configured(OcrProfile ocr, String budget) {
        try {
            return new IndexPipeline(ocr, budget == null ? DEFAULT_CHUNK_CODE_POINTS : Integer.parseInt(budget));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(BUDGET_ENV + " must be a positive integer", ex);
        }
    }

    String version() {
        String base = "xberg-1.5.4-markdown-ir-source-pages-slides-order-sheets-table-rows-formula-cache-structure-assets-pages-word-slides-v12-heading-"
                + maxChunkCodePoints + "-table-groups-v2";
        var verifier = ServiceLoader.load(PdfBlankPageVerifier.class).findFirst();
        if (verifier.isPresent()) {
            base += "-" + verifier.get().version();
        }
        if (excelProvider != null) {
            base += "-" + excelProvider;
        }
        return ocr.enabled() ? base + "-tesseract-" + ocr.digest() : base;
    }
}
