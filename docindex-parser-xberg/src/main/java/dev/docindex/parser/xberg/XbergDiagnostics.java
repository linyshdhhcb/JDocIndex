package dev.docindex.parser.xberg;

import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.ParserDiagnostics.Impact;
import dev.docindex.api.ParserDiagnostics.OcrFailure;
import dev.docindex.api.ParserDiagnostics.Warning;
import io.xberg.ExtractedDocument;
import io.xberg.OcrPageFailure;
import io.xberg.ProcessingWarning;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

final class XbergDiagnostics {
    private XbergDiagnostics() {
    }

    static ParserDiagnostics map(ExtractedDocument document) {
        return map(document, Optional.empty());
    }

    static ParserDiagnostics map(ExtractedDocument document, Optional<ProcessingWarning> coverageWarning) {
        var warnings = document.processingWarnings() == null ? List.<ProcessingWarning>of()
                : document.processingWarnings();
        var failures = document.ocrPageFailures() == null ? List.<OcrPageFailure>of() : document.ocrPageFailures();
        return new ParserDiagnostics(warnings.size() + (coverageWarning.isPresent() ? 1 : 0),
                Stream.concat(coverageWarning.stream(), warnings.stream()).limit(ParserDiagnostics.MAX_ENTRIES)
                .map(XbergDiagnostics::warning).toList(), failures.size(),
                failures.stream().limit(ParserDiagnostics.MAX_ENTRIES).map(XbergDiagnostics::ocrFailure).toList());
    }

    private static Warning warning(ProcessingWarning warning) {
        String source = Objects.toString(warning.source(), "");
        String message = Objects.toString(warning.message(), "");
        String boundedSource = clip(source, ParserDiagnostics.MAX_SOURCE_LENGTH);
        String boundedMessage = clip(message, ParserDiagnostics.MAX_DETAIL_LENGTH);
        return new Warning(boundedSource, boundedMessage, impact(source, message),
                boundedSource.length() < source.length() || boundedMessage.length() < message.length());
    }

    private static OcrFailure ocrFailure(OcrPageFailure failure) {
        String error = Objects.toString(failure.error(), "");
        String boundedError = clip(error, ParserDiagnostics.MAX_DETAIL_LENGTH);
        return new OcrFailure(failure.page() > 0 ? failure.page() : null, boundedError, failure.recovered(),
                boundedError.length() < error.length());
    }

    private static Impact impact(String source, String message) {
        // These messages describe known losses in Xberg 1.5.4's lenient and worksheet budget paths.
        if (source.equals(XlsxSheetCoverageCheck.SOURCE)) {
            return Impact.INCOMPLETE_CONTENT;
        }
        if (source.equals("parse-fallback")) {
            return message.startsWith("the plain-text content was truncated to ")
                    ? Impact.TRUNCATED_CONTENT : Impact.INCOMPLETE_CONTENT;
        }
        if (source.equals("excel") && message.startsWith("Sheet '")
                && message.contains("was skipped: its cells did not fit in the remaining table-cell budget")) {
            return Impact.INCOMPLETE_CONTENT;
        }
        return Impact.REVIEW;
    }

    private static String clip(String text, int limit) {
        if (text.length() <= limit) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end);
    }
}
