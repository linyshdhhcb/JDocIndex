package dev.docindex.store.postgres;

import dev.docindex.api.EmbeddingText;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class PostgresHashes {
    private PostgresHashes() {
    }

    public static String profileHash(String provider, String model, String digest, int dimensions, Integer maxTokens) {
        return PostgresHashes.hash(provider, "cosine", "2", EmbeddingText.DOCUMENT, EmbeddingText.QUERY,
                model, digest, Integer.toString(dimensions), EmbeddingText.ESTIMATOR, "none", String.valueOf(maxTokens));
    }

    public static String hash(String... values) {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
        var length = ByteBuffer.allocate(Integer.BYTES);
        for (String value : values) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            length.putInt(0, bytes.length);
            digest.update(length.array());
            digest.update(bytes);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
