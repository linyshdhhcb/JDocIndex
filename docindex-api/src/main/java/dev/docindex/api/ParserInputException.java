package dev.docindex.api;

import java.io.IOException;

/** An input or profile that cannot succeed on retry without a change. */
public final class ParserInputException extends IOException {
    public enum Reason { PDF_PASSWORD_REQUIRED, DOCUMENT_PARSE_FAILED, OCR_NOT_CONFIGURED, PARSER_RESOURCE_LIMIT }

    private final Reason reason;

    public ParserInputException(Reason reason, Throwable cause) {
        super(reason.name(), cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
