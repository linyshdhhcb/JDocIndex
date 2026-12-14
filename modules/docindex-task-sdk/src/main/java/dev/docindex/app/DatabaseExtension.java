package dev.docindex.app;

import dev.docindex.app.jdbc.*;


import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ServiceLoader;

/** Optional administrative operations of the original server deployment. */
public interface DatabaseExtension {
    DataSource source(String url, String user, String password);
    DataSource configured();
    IndexDatabase.Health inspect() throws SQLException;
    int importData(DataSource source, Path root, DataSource target, JDocIndex.Config config,
                   JobEmbeddings embeddings, String name) throws IOException, SQLException;
    default int syncH2(DataSource source, Path root, DataSource target, JDocIndex.Config config, String name)
            throws IOException, SQLException {
        throw new java.sql.SQLFeatureNotSupportedException("Active snapshot import unavailable");
    }
    ArchiveFiles.Report archive(Path data, Path archive, boolean restore)
            throws SQLException, IOException, InterruptedException;

    static DatabaseExtension installed() {
        var providers = ServiceLoader.load(DatabaseExtension.class).iterator();
        if (!providers.hasNext()) throw new IllegalArgumentException("Full database extension required");
        var result = providers.next();
        if (providers.hasNext()) throw new IllegalArgumentException("Ambiguous database extensions");
        return result;
    }
}
