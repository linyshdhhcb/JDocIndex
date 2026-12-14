package dev.docindex.lucene;

import dev.docindex.app.jdbc.ProjectionProvider;
import java.nio.file.Path;
import javax.sql.DataSource;

public final class LuceneProvider implements ProjectionProvider {
    @Override public Managed open(DataSource db, String namespace, String collection, Path directory) {
        return LiveLuceneIndex.tasks(db, namespace, collection, directory);
    }
}
