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
        org.junit.jupiter.api.Assertions.assertTrue(IndexPipeline.DEFAULT.parserProfile()
                .matches("xberg-1[.]5[.]4-markdown-ir2-v13-[a-z]+-[a-z0-9_]+-[a-f0-9]{64}"
                        + java.util.regex.Pattern.quote(verifier)));
        assertEquals(IndexPipeline.DEFAULT.version(), IndexPipeline.configured(off, "2048").version());
        var smaller = IndexPipeline.configured(off, "240");
        assertEquals(240, smaller.maxChunkCodePoints());
        assertNotEquals(IndexPipeline.DEFAULT.version(), smaller.version());
        var ocr = new OcrProfile(Path.of("data"), List.of("eng"), "a".repeat(64));
        assertEquals(IndexPipeline.DEFAULT.parserProfile(), smaller.parserProfile());
        assertEquals(smaller.parserProfile() + "-tesseract-" + ocr.digest(),
                IndexPipeline.configured(ocr, "240").parserProfile());
    }

    @Test
    void refusesToSilentlyIgnoreRequestedEnhancement() {
        IndexPipeline.checkEnhancement("false");
        var failure = assertThrows(IllegalArgumentException.class, () -> IndexPipeline.checkEnhancement("true"));
        assertEquals("MINERU_NOT_CONFIGURED", failure.getMessage().split(":")[0]);
        assertThrows(IllegalArgumentException.class, () -> IndexPipeline.checkEnhancement("auto"));
    }

    @Test
    void rejectsInvalidBudgets() {
        for (String value : List.of("", "0", "-1", "240x", "2147483648")) {
            assertThrows(IllegalArgumentException.class, () -> IndexPipeline.configured(OcrProfile.disabled(), value));
        }
    }
}
