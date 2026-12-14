package dev.docindex.core.parser;

import java.io.IOException;
import java.time.Duration;

/** The parser did not finish within its process deadline. */
public final class ParserTimeoutException extends IOException {
    public ParserTimeoutException(Duration timeout) {
        super("Parser process exceeded its timeout of " + timeout);
    }
}
