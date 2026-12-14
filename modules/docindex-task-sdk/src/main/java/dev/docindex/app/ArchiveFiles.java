package dev.docindex.app;

import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.core.parser.FrozenIndexDocument;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

public final class ArchiveFiles {
    public static final String DUMP = "index.dump";
    public static final String INDEX = "backup.json";
    public record Manifest(int version, Map<String,String> hashes) {}
    public record Report(String operation, int generations, int files) {}
    public record Ref(Scope scope, String snapshot, String name, long size, String inputHash,
                       String artifact, String manifest, String quality) {}

    public static void validate(Path root, Ref ref) throws IOException {
        FrozenIndexDocument.snapshot(root.resolve("snapshots"), ref.snapshot(), ref.name(), ref.size(), ref.inputHash());
        if (ref.artifact() != null) {
            var doc = FrozenIndexDocument.read(root.resolve("artifacts"), ref.artifact(), ref.scope(), ref.inputHash());
            if (!doc.manifestHash().equals(ref.manifest()) || !doc.qualityHash().equals(ref.quality())) {
                throw new IOException("Frozen artifact and database disagree");
            }
        }
    }

    public static void copy(Path root, Path target, Path source) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) || !source.toRealPath().equals(source)
                || !source.startsWith(root)) throw new IOException("Unsafe file in backup");
        var destination = target.resolve(root.relativize(source));
        Files.createDirectories(destination.getParent());
        if (!destination.getParent().toRealPath().equals(destination.getParent()) || Files.isSymbolicLink(destination))
            throw new IOException("Unsafe backup destination");
        if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) Files.copy(source, destination);
    }

    public static Map<String,String> hashes(Path archive) throws IOException {
        var result = new TreeMap<String,String>();
        result.put(DUMP, hash(archive.resolve(DUMP)));
        try (var paths = Files.walk(archive.resolve("data"))) {
            for (var path : paths.toList()) {
                if (!path.toRealPath().equals(path)) throw new IOException("Backup contains links");
                if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    result.put(portable(archive.relativize(path)), hash(path));
                }
            }
        }
        return result;
    }

    public static String portable(Path path) {
        return path.toString().replace(java.io.File.separatorChar, '/');
    }

    public static String hash(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid backup entry");
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            int n;
            while ((n = stream.read(buffer)) != -1) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
