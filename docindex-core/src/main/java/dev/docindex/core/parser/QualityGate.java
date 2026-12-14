package dev.docindex.core.parser;

import dev.docindex.api.ReviewPolicy;

import java.util.List;

/** Unknown warnings fail closed. Review can waive only the explicitly listed soft limitations. */
final class QualityGate {
    static final String VERSION = "quality-v1";

    private QualityGate() {}

    static String conclusion(ReviewPolicy policy, List<String> warnings) {
        for (String warning : warnings) {
            switch (warning) {
                case "REVIEW_PDF_EXCLUSIONS", "TEXT_ENCODING_REVIEW", "ORIGINAL_PAGE_COVERAGE_UNKNOWN", "NON_PARAGRAPH_BLOCKS_REQUIRE_REVIEW",
                        LocalDocumentProcessor.PDF_PAGES_UNMAPPED, LocalDocumentProcessor.PARSER_WARNING,
                        "DOCX_MERGE_REVIEW", "DOCX_STRUCTURE_UNVERIFIED", "DOCX_CONTENT_POLICY_REVIEW" -> {}
                default -> { return "FAILED"; }
            }
        }
        if (policy != ReviewPolicy.MANUAL && warnings.isEmpty()) {
            return "PASS";
        }
        if (policy == ReviewPolicy.ALLOW_UNPAGED && warnings.equals(List.of("ORIGINAL_PAGE_COVERAGE_UNKNOWN"))) {
            return "PASS_WITH_WARNINGS";
        }
        return "REVIEW_REQUIRED";
    }
}
