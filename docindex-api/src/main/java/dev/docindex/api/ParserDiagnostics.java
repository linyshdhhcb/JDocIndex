package dev.docindex.api;

import java.util.List;
import java.util.Objects;

/** Bounded diagnostic evidence from the parser. Counts include entries omitted from the report. */
public record ParserDiagnostics(int warningCount, List<Warning> warnings,
                                int ocrFailureCount, List<OcrFailure> ocrFailures) {
    public static final int MAX_ENTRIES = 64;
    public static final int MAX_SOURCE_LENGTH = 80;
    public static final int MAX_DETAIL_LENGTH = 512;
    public static final ParserDiagnostics EMPTY = new ParserDiagnostics(0, List.of(), 0, List.of());

    public ParserDiagnostics {
        warnings = List.copyOf(warnings);
        ocrFailures = List.copyOf(ocrFailures);
        if (warnings.size() != Math.min(warningCount, MAX_ENTRIES)
                || ocrFailures.size() != Math.min(ocrFailureCount, MAX_ENTRIES)) {
            throw new IllegalArgumentException("Parser diagnostic counts do not match the retained entries");
        }
    }

    public enum Impact { REVIEW, INCOMPLETE_CONTENT, TRUNCATED_CONTENT }

    public record Warning(String source, String message, Impact impact, boolean shortened) {
        public Warning {
            checkLength(source, MAX_SOURCE_LENGTH);
            checkLength(message, MAX_DETAIL_LENGTH);
            Objects.requireNonNull(impact, "impact");
        }
    }

    /** Source page is one-based when the binding supplied a valid number. */
    public record OcrFailure(Integer page, String error, boolean recovered, boolean shortened) {
        public OcrFailure {
            checkLength(error, MAX_DETAIL_LENGTH);
            if (page != null && page < 1) {
                throw new IllegalArgumentException("Invalid OCR failure page");
            }
        }
    }

    private static void checkLength(String value, int limit) {
        if (Objects.requireNonNull(value, "diagnostic text").length() > limit) {
            throw new IllegalArgumentException("Parser diagnostic text exceeds its limit");
        }
    }
}
