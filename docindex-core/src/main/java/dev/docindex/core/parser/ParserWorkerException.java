package dev.docindex.core.parser;

import java.io.IOException;

/** A worker failure with bounded diagnostics available to the caller. */
public final class ParserWorkerException extends IOException {
    private final ParserProcessRunner.Result process;

    ParserWorkerException(ParserProcessRunner.Result process) {
        super("Parser worker exited with status " + process.exitCode());
        this.process = process;
    }

    public ParserProcessRunner.Result process() {
        return process;
    }
}
