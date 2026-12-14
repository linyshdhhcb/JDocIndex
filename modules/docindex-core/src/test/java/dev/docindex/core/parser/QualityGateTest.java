package dev.docindex.core.parser;

import dev.docindex.api.ReviewPolicy;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QualityGateTest {
    @Test
    void onlyAnExplicitPolicyCanReleaseVerifiedOrUnpagedContent() {
        var unpaged = List.of("ORIGINAL_PAGE_COVERAGE_UNKNOWN");
        assertEquals("REVIEW_REQUIRED", QualityGate.conclusion(ReviewPolicy.MANUAL, List.of()));
        assertEquals("REVIEW_REQUIRED", QualityGate.conclusion(ReviewPolicy.VERIFIED, unpaged));
        assertEquals("PASS", QualityGate.conclusion(ReviewPolicy.VERIFIED, List.of()));
        assertEquals("PASS_WITH_WARNINGS", QualityGate.conclusion(ReviewPolicy.ALLOW_UNPAGED, unpaged));
        for (var policy : ReviewPolicy.values()) {
            assertEquals("REVIEW_REQUIRED", QualityGate.conclusion(policy, List.of("TEXT_ENCODING_REVIEW")));
            assertEquals("FAILED", QualityGate.conclusion(policy, List.of("PDF_PAGE_COVERAGE_INCOMPLETE")));
            assertEquals("FAILED", QualityGate.conclusion(policy, List.of("UNKNOWN")));
        }
    }
}
