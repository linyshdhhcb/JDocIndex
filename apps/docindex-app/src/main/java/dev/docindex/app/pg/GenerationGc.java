package dev.docindex.app.pg;

import dev.docindex.app.*;
import dev.docindex.app.jdbc.*;

import dev.docindex.store.postgres.PostgresMaintenance;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;

public final class GenerationGc {
    public record Report(boolean applied, int candidates, int purged, int expiredCacheEntries) {}

    public static Report run(DataSource db, Path data, UUID collection, int days, boolean apply)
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
                    ManagedFiles.remove(root, candidate.snapshot(), candidate.artifact());
                    gc.finish(candidate);
                    purged++;
                }
            }
            return new Report(true, jobs.size(), purged, gc.expireCache(collection, days));
        }
    }
}
