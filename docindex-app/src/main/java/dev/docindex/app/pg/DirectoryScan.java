package dev.docindex.app.pg;

import dev.docindex.app.*;
import dev.docindex.app.jdbc.*;

import dev.docindex.api.InputSnapshot;
import dev.docindex.store.postgres.PostgresCollections.CollectionProfile;
import dev.docindex.store.postgres.PostgresScan;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;

public final class DirectoryScan {
    public static TaskBackend.Scan run(DataSource db, CollectionProfile collection, Path directory, Path snapshots,
                                long maxBytes, String pipeline, boolean prune) throws IOException, SQLException {
        return ScanFiles.run(directory, snapshots, maxBytes, pipeline, (managed, path, rule) -> {
            var scan = new PostgresScan(db, collection, path, rule, prune);
            return new ScanFiles.Session() {
                public boolean ingest(String relative, InputSnapshot snapshot, String version) throws SQLException {
                    return scan.ingest(relative, snapshots, snapshot, version);
                }
                public TaskBackend.Scan complete(int size) throws SQLException {
                    return new TaskBackend.Scan(scan.id(), size, scan.complete(size));
                }
                public void fail(String relative) throws SQLException { scan.fail(relative); }
                public void close() throws SQLException { scan.close(); }
            };
        });
    }
}
