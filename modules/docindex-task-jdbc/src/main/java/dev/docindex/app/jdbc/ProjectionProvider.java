package dev.docindex.app.jdbc;

import dev.docindex.rag.jdbc.JdbcRagIndex;
import java.io.IOException;
import java.nio.file.Path;
import javax.sql.DataSource;

public interface ProjectionProvider {
    interface Managed extends JdbcRagIndex.Refreshable, java.io.Closeable {}
    Managed open(DataSource db, String namespace, String collection, Path directory) throws IOException;
}
