package dev.docindex.app.jdbc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

public final class ManagedFiles {
    public static void remove(Path root, String snapshot, String artifact) throws IOException {
        if (snapshot != null) {
            var ref = snapshot;
            if (!ref.matches("input-[a-zA-Z0-9_-]+/document[.][a-zA-Z0-9]{1,16}")) {
                throw new IOException("Unsafe snapshot reference");
            }
            Path file = root.resolve("snapshots").resolve(ref);
            if (safeDirectory(root, file.getParent())) {
                Files.deleteIfExists(file);
                Files.deleteIfExists(file.getParent());
            }
        }
        if (artifact != null) {
            String ref = artifact;
            if (!ref.matches("document-[0-9a-f-]{36}")) throw new IOException("Unsafe artifact reference");
            Path dir = root.resolve("artifacts").resolve(ref);
            if (safeDirectory(root, dir)) {
                try (var entries = Files.list(dir)) {
                    for (var file : entries.toList()) {
                        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                            throw new IOException("Unexpected entry in artifact");
                        }
                        Files.deleteIfExists(file);
                    }
                }
                Files.deleteIfExists(dir);
            }
        }
    }

    private static boolean safeDirectory(Path root, Path dir) throws IOException {
        if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || !dir.toRealPath().equals(dir)
                || !dir.startsWith(root)) throw new IOException("Unsafe managed directory");
        return true;
    }
}
