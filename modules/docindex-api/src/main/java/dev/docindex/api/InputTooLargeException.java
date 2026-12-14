package dev.docindex.api;

import java.io.IOException;

/** The input exceeded the configured snapshot byte limit. */
public final class InputTooLargeException extends IOException {
    private final long limitBytes;

    public InputTooLargeException(long limitBytes) {
        super("Input exceeds the snapshot limit of " + limitBytes + " bytes");
        this.limitBytes = limitBytes;
    }

    public long limitBytes() {
        return limitBytes;
    }
}
