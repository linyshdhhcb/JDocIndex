package dev.docindex.app;

import javax.sql.DataSource;
import java.sql.SQLException;

public final class H2Tasks implements TaskBackend {
    @Override public boolean supports(String product) { return "H2".equals(product); }

    @Override public JdbcCatalog open(DataSource db, Context context) {
        var catalog = new JdbcCatalog(db, context.settings(), context.embeddings());
        catalog.restrict(context.session());
        return catalog;
    }

    @Override public int migrate(DataSource db) throws SQLException {
        boolean installed;
        try (var c = db.getConnection(); var r = c.getMetaData().getTables(null, c.getSchema(), "%", null)) {
            installed = false;
            while (r.next()) if ("jdi_catalog_v1".equalsIgnoreCase(r.getString("TABLE_NAME"))) installed = true;
        }
        JdbcJobs.install(db);
        dev.docindex.rag.adapters.JdbcRagKeys.install(db);
        return installed ? 0 : 1;
    }
}
