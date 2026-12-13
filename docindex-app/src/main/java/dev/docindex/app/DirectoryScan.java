package dev.docindex.app;

import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import dev.docindex.store.postgres.PostgresCollections.CollectionProfile;
import dev.docindex.store.postgres.PostgresScan;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

final class DirectoryScan {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final String RULE = WINDOWS ? "relative-sha256-v1-folded" : "relative-sha256-v1";
    record Result(UUID scanId, int files, int pruned) {}
    private record Entry(Path path, Object identity, long size, FileTime modified) {}

    static Result run(DataSource db, CollectionProfile collection, Path directory, Path snapshots,
                      long maxBytes, String pipeline, boolean prune) throws IOException, SQLException {
        return run(db, collection, directory, snapshots, maxBytes, pipeline, prune, null);
    }

    static Result run(DataSource db, CollectionProfile collection, Path directory, Path snapshots,
                      long maxBytes, String pipeline, boolean prune, JdbcJobs jobs) throws IOException, SQLException {
        if (Files.isSymbolicLink(directory)) throw new IOException("Scan root must not be a link");
        Path root = directory.toRealPath();
        Path managed = snapshots.toAbsolutePath().normalize().getParent();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || managed.startsWith(root) || root.startsWith(managed)) {
            throw new IOException("Scan root must be a directory outside the managed data store");
        }
        var store = new LocalInputSnapshotStore(snapshots, maxBytes);
        String path = normalize(root.toString());
        try (var scan = jobs == null ? new PostgresScan(db, collection, path, RULE, prune) : null;
             var jdbc = jobs == null ? null : new JdbcScan(jobs, collection, managed, path, RULE, prune)) {
            String current = null;
            try {
                var rootBefore = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                var files = inventory(root);
                for (var item : files.entrySet()) {
                    current = item.getKey();
                    Path file = item.getValue().path();
                    if (!file.toRealPath().startsWith(root)) throw new IOException("Path escaped scan root");
                    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                        var snapshot = store.capture(input, file.getFileName().toString());
                        if (!(jdbc == null ? scan.ingest(current, snapshots, snapshot, pipeline)
                                : jdbc.ingest(current, snapshot, pipeline))) {
                            Files.delete(snapshot.path());
                            Files.delete(snapshot.path().getParent());
                        }
                    }
                }
                current = null;
                var rootAfter = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!rootAfter.isDirectory() || !java.util.Objects.equals(rootBefore.fileKey(), rootAfter.fileKey())
                        || !files.equals(inventory(root)) || Thread.currentThread().isInterrupted()) {
                    throw new IOException("Directory changed or scan interrupted");
                }
                if (jdbc != null) return jdbc.complete(files.size());
                return new Result(scan.id(), files.size(), scan.complete(files.size()));
            } catch (IOException | RuntimeException | SQLException failure) {
                if (scan != null) scan.fail(current);
                if (failure instanceof java.io.UncheckedIOException io) throw io.getCause();
                throw failure;
            }
        }
    }

    private static Map<String, Entry> inventory(Path root) throws IOException {
        var files = new TreeMap<String, Entry>();
        try (var paths = Files.walk(root)) {
            var iterator = paths.iterator();
            while (iterator.hasNext()) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Scan interrupted");
                Path path = iterator.next();
                var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isDirectory() && !attrs.isOther()) continue;
                if (!attrs.isRegularFile() || attrs.isOther() || attrs.isSymbolicLink()) {
                    throw new IOException("Links and special files prevent a complete scan");
                }
                String relative = normalize(root.relativize(path).toString());
                if (files.put(relative, new Entry(path, attrs.fileKey(), attrs.size(), attrs.lastModifiedTime())) != null) {
                    throw new IOException("Ambiguous relative path");
                }
            }
        }
        return files;
    }

    private static String normalize(String value) {
        return WINDOWS ? value.replace('\\', '/').toLowerCase(Locale.ROOT) : value;
    }
}
