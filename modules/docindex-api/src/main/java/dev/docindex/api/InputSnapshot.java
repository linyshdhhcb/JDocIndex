package dev.docindex.api;

import java.nio.file.Path;
import java.util.Objects;

/** Reference to the local bytes captured for a document operation. */
public record InputSnapshot(Path path, String originalFileName, long sizeBytes, String sha256) {
    public InputSnapshot {
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        Objects.requireNonNull(originalFileName, "originalFileName");
        Objects.requireNonNull(sha256, "sha256");
        if (originalFileName.isBlank()) {
            throw new IllegalArgumentException("originalFileName must not be blank");
        }
        if (sizeBytes < 0) {
            throw new IllegalArgumentException("sizeBytes must be nonnegative");
        }
        if (!sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("sha256 must contain 64 lowercase hexadecimal characters");
        }
    }
}
