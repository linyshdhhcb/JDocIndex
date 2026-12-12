package dev.docindex.app;

import java.io.IOException;
import java.util.Objects;

/** Content-affecting settings shared by local processing, ingest identity and the worker. */
record IndexPipeline(OcrProfile ocr, int maxChunkCodePoints) {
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
        return configured(OcrProfile.fromEnvironment(), System.getenv(BUDGET_ENV));
    }

    static IndexPipeline configured(OcrProfile ocr, String budget) {
        try {
            return new IndexPipeline(ocr, budget == null ? DEFAULT_CHUNK_CODE_POINTS : Integer.parseInt(budget));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(BUDGET_ENV + " must be a positive integer", ex);
        }
    }

    String version() {
        String base = "xberg-1.5.4-markdown-ir-source-pages-slides-order-sheets-table-rows-formula-cache-diagnostics-v7-heading-"
                + maxChunkCodePoints + "-table-groups-v2";
        return ocr.enabled() ? base + "-tesseract-" + ocr.digest() : base;
    }
}
