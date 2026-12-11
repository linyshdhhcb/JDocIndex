package dev.docindex.core.snapshot;

import dev.docindex.api.InputSnapshot;
import dev.docindex.api.InputTooLargeException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Creates a separately owned, bounded file snapshot in the application's local store. */
public final class LocalInputSnapshotStore {
    private static final Pattern SAFE_EXTENSION = Pattern.compile("[a-zA-Z0-9]{1,16}");

    private final Path root;
    private final long maxBytes;

    public LocalInputSnapshotStore(Path root, long maxBytes) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        this.maxBytes = maxBytes;
    }

    public InputSnapshot capture(Path source) throws IOException {
        Objects.requireNonNull(source, "source");
        if (!Files.isRegularFile(source)) {
            throw new IOException("Snapshot input must be a regular file");
        }
        try (InputStream input = Files.newInputStream(source)) {
            return capture(input, source.getFileName().toString());
        }
    }

    /** Copies bytes from the current stream position; the caller owns and closes the stream. */
    public InputSnapshot capture(InputStream input, String originalFileName) throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(originalFileName, "originalFileName");
        if (originalFileName.isBlank()) {
            throw new IllegalArgumentException("originalFileName must not be blank");
        }

        Path directory = Files.createTempDirectory(Files.createDirectories(root), "input-");
        Path staged = directory.resolve("partial");
        Path target = directory.resolve(snapshotFileName(originalFileName));
        try {
            MessageDigest digest = newSha256();
            long size = writeSnapshot(input, staged, digest);
            InputSnapshot snapshot = new InputSnapshot(target, originalFileName, size,
                    HexFormat.of().formatHex(digest.digest()));
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
            return snapshot;
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(staged);
                Files.delete(directory);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private long writeSnapshot(InputStream input, Path staged, MessageDigest digest) throws IOException {
        byte[] buffer = new byte[16 * 1024];
        long size = 0;
        try (FileChannel file = FileChannel.open(staged, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            OutputStream output = Channels.newOutputStream(file);
            while (true) {
                int readLimit = (int) Math.min(buffer.length - 1L, maxBytes - size) + 1;
                int read = input.read(buffer, 0, readLimit);
                if (read == -1) {
                    break;
                }
                if (read == 0) {
                    throw new IOException("Snapshot input stream made no progress");
                }
                if (read > maxBytes - size) {
                    throw new InputTooLargeException(maxBytes);
                }
                output.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                size += read;
            }
            file.force(true);
        }
        return size;
    }

    private static String snapshotFileName(String originalFileName) {
        int dot = originalFileName.lastIndexOf('.');
        if (dot > 0) {
            String extension = originalFileName.substring(dot + 1);
            if (SAFE_EXTENSION.matcher(extension).matches()) {
                return "document." + extension.toLowerCase(Locale.ROOT);
            }
        }
        return "document.bin";
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
