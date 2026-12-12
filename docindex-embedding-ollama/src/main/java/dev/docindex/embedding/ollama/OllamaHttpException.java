package dev.docindex.embedding.ollama;

import java.io.IOException;

/** A non-successful response from the configured Ollama server. */
public final class OllamaHttpException extends IOException {
    private final int statusCode;
    private final boolean inputTooLong;

    OllamaHttpException(int statusCode, boolean inputTooLong) {
        super(inputTooLong ? "Embedding input exceeds the Ollama model context length (HTTP 400)"
                : "Ollama HTTP status " + statusCode);
        this.statusCode = statusCode;
        this.inputTooLong = inputTooLong;
    }

    public int statusCode() {
        return statusCode;
    }

    public boolean inputTooLong() {
        return inputTooLong;
    }
}
