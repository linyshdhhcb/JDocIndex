package dev.docindex.core.parser;

import dev.docindex.api.ParserInputException.Reason;

import java.io.IOException;

/** A worker failure with bounded diagnostics available to the caller. */
public final class ParserWorkerException extends IOException {
    public static final int NATIVE_LOAD_FAILED = 71;
    public static int exitCode(Reason reason) {
        return switch (reason) {
            case OCR_NOT_CONFIGURED -> 72;
            case PDF_PASSWORD_REQUIRED -> 73;
            case DOCUMENT_PARSE_FAILED -> 74;
            case PARSER_RESOURCE_LIMIT -> 75;
        };
    }

    public java.util.Optional<Reason> rejection() {
        return java.util.Arrays.stream(Reason.values()).filter(reason -> exitCode(reason) == process.exitCode()).findFirst();
    }

    private final ParserProcessRunner.Result process;

    ParserWorkerException(ParserProcessRunner.Result process) {
        super(description(process.exitCode()));
        this.process = process;
    }

    public static String description(int code) {
        return switch (code) {
            case NATIVE_LOAD_FAILED -> "NATIVE_LOAD_FAILED: check Xberg native libraries and JDK 25";
            case 73 -> "PDF_PASSWORD_REQUIRED: supply an unlocked copy of the PDF";
            case 75 -> "PARSER_RESOURCE_LIMIT: split the document or reduce embedded image size";
            case 74 -> "DOCUMENT_PARSE_FAILED: the document could not be parsed";
            case 72 -> "OCR_NOT_CONFIGURED: set DOCINDEX_OCR_TESSDATA_DIR and DOCINDEX_OCR_LANGUAGES";
            default -> "Parser worker exited with status " + code;
        };
    }

    public ParserProcessRunner.Result process() {
        return process;
    }
}
