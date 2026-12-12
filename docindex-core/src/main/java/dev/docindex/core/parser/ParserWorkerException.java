package dev.docindex.core.parser;

import java.io.IOException;

/** A worker failure with bounded diagnostics available to the caller. */
public final class ParserWorkerException extends IOException {
    public static final int NATIVE_LOAD_FAILED = 71;
    public static final int OCR_NOT_CONFIGURED = 72;
    private final ParserProcessRunner.Result process;

    ParserWorkerException(ParserProcessRunner.Result process) {
        super(description(process.exitCode()));
        this.process = process;
    }

    public static String description(int code) {
        return switch (code) {
            case NATIVE_LOAD_FAILED -> "NATIVE_LOAD_FAILED: check Xberg native libraries and JDK 25";
            case OCR_NOT_CONFIGURED -> "OCR_NOT_CONFIGURED: set DOCINDEX_OCR_TESSDATA_DIR and DOCINDEX_OCR_LANGUAGES";
            default -> "Parser worker exited with status " + code;
        };
    }

    public ParserProcessRunner.Result process() {
        return process;
    }
}
