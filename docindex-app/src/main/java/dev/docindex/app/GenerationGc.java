package dev.docindex.app;

import dev.docindex.store.postgres.PostgresMaintenance;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;

final class GenerationGc {
    record Report(boolean applied, int candidates, int purged, int expiredCacheEntries) {}

    static Report run(DataSource db, Path data, UUID collection, int days, boolean apply)
            throws IOException, SQLException {
        try (var maintenance = PostgresMaintenance.lease(db, null, false)) {
            if (maintenance == null) throw new IOException("Maintenance already running");
            var gc = new PostgresMaintenance(db);
            var jobs = gc.candidates(collection, days);
            int purged = 0;
            if (!apply) return new Report(false, jobs.size(), 0, 0);
            Path root = data.toRealPath();
            for (var job : jobs) {
                try (var guard = PostgresMaintenance.lease(db, job, false)) {
                    if (guard == null) continue;
                    var candidate = gc.mark(collection, job, days);
                    if (candidate == null) continue;
                    if (candidate.snapshot() != null) {
                        var ref = candidate.snapshot();
                        if (!ref.matches("input-[a-zA-Z0-9_-]+/document[.][a-zA-Z0-9]{1,16}")) {
                            throw new IOException("Unsafe snapshot reference");
                        }
                        Path file = root.resolve("snapshots").resolve(ref);
                        if (safeDirectory(root, file.getParent())) {
                            Files.deleteIfExists(file);
                            Files.deleteIfExists(file.getParent());
                        }
                    }
                    if (candidate.artifact() != null) {
                        String ref = candidate.artifact();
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
                    gc.finish(candidate);
                    purged++;
                }
            }
            return new Report(true, jobs.size(), purged, gc.expireCache(collection, days));
        }
    }

    private static boolean safeDirectory(Path root, Path dir) throws IOException {
        if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || !dir.toRealPath().equals(dir)
                || !dir.startsWith(root)) throw new IOException("Unsafe managed directory");
        return true;
    }
}
