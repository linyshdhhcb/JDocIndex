package dev.docindex.task;

import java.sql.SQLException;
import java.util.ServiceLoader;
import javax.sql.DataSource;

/** ServiceLoader extension point. Opening a store must never provision its schema. */
public interface TaskProvider<C, S extends TaskStore> {
    boolean supports(String product);
    int migrate(DataSource database) throws SQLException;
    S open(DataSource database, C context);

    static <P extends TaskProvider<?, ?>> P resolve(Class<P> type, DataSource database) throws SQLException {
        String product;
        try (var connection = database.getConnection()) {
            product = connection.getMetaData().getDatabaseProductName();
        }
        TaskProvider.class.getModule().addUses(type);
        P selected = null;
        for (var provider : ServiceLoader.load(type)) {
            if (!provider.supports(product)) continue;
            if (selected != null) throw new SQLException("Ambiguous task providers for " + product, "0A000");
            selected = provider;
        }
        if (selected == null) throw new SQLException("No task provider for " + product, "0A000");
        return selected;
    }
}
