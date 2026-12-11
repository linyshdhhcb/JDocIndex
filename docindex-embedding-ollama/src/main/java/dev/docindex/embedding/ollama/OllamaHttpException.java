package dev.docindex.embedding.ollama;

import java.io.IOException;

/** A non-successful response from the configured Ollama server. */
public final class OllamaHttpException extends IOException {
    private final int statusCode;

    OllamaHttpException(int statusCode) {
        super("Ollama HTTP status " + statusCode);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }
}
