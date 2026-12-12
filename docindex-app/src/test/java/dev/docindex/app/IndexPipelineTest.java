package dev.docindex.app;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IndexPipelineTest {
    @Test
    void keepsTheExistingDefaultIdentityAndSeparatesBudgetAndOcrChanges() {
        var off = OcrProfile.disabled();
        String verifier = java.util.ServiceLoader.load(dev.docindex.api.PdfBlankPageVerifier.class)
                .findFirst().map(provider -> "-" + provider.version()).orElse("");
        assertEquals("xberg-1.5.4-markdown-ir-source-pages-slides-order-sheets-table-rows-formula-cache-structure-assets-pages-word-slides-v12-heading-2048-table-groups-v2" + verifier,
                IndexPipeline.configured(off, null).version());
        assertEquals(IndexPipeline.DEFAULT.version(), IndexPipeline.configured(off, "2048").version());
        var smaller = IndexPipeline.configured(off, "240");
        assertEquals(240, smaller.maxChunkCodePoints());
        assertNotEquals(IndexPipeline.DEFAULT.version(), smaller.version());
        var ocr = new OcrProfile(Path.of("data"), List.of("eng"), "a".repeat(64));
        assertEquals(smaller.version() + "-tesseract-" + ocr.digest(), IndexPipeline.configured(ocr, "240").version());
    }

    @Test
    void rejectsInvalidBudgets() {
        for (String value : List.of("", "0", "-1", "240x", "2147483648")) {
            assertThrows(IllegalArgumentException.class, () -> IndexPipeline.configured(OcrProfile.disabled(), value));
        }
    }
}
