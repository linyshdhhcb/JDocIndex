package dev.docindex.app;

import javax.sql.DataSource;
import java.sql.SQLException;

public final class IndexDatabase {
    private IndexDatabase() {
    }

    public static boolean h2() { return System.getenv().getOrDefault("DOCINDEX_JDBC_URL", "").startsWith("jdbc:h2:"); }

    // File-backed jobs must survive an abrupt process exit. Respect an explicit operator override.
    static String durableUrl(String url) {
        if (!url.startsWith("jdbc:h2:file:")) return url;
        for (String option : url.split(";")) {
            if (option.split("=", 2)[0].trim().equalsIgnoreCase("WRITE_DELAY")) return url;
        }
        return url + (url.endsWith(";") ? "" : ";") + "WRITE_DELAY=0";
    }

    public static DataSource tasks() {
        if (!h2()) return DatabaseExtension.installed().configured();
        String password = System.getenv("DOCINDEX_JDBC_PASSWORD");
        if (password == null || password.isBlank()) throw new IllegalArgumentException("DOCINDEX_JDBC_PASSWORD required");
        return h2Source(System.getenv("DOCINDEX_JDBC_URL"),
                System.getenv().getOrDefault("DOCINDEX_JDBC_USER","docindex"), password);
    }

    public static DataSource h2Source(String url, String user, String password) {
        if (!url.startsWith("jdbc:h2:")) throw new IllegalArgumentException("Expected H2 URL");
        try {
            var type = Class.forName("org.h2.jdbcx.JdbcDataSource");
            var source = type.getConstructor().newInstance();
            type.getMethod("setURL", String.class).invoke(source, durableUrl(url));
            type.getMethod("setUser", String.class).invoke(source, user);
            type.getMethod("setPassword", String.class).invoke(source, password);
            return (DataSource) source;
        } catch (ReflectiveOperationException e) { throw new IllegalArgumentException("H2 JDBC driver required", e); }
    }

    public static int migrate() {
        try { return JDocIndex.migrate(tasks()); }
        catch (RuntimeException e) { throw new IllegalArgumentException("database migration failed", e); }
    }

    static int migrate(DataSource db) { return JDocIndex.migrate(db); }

    public static Health inspect() throws SQLException {
        if (h2()) {
            try (var c = tasks().getConnection(); var s = c.createStatement()) {
                s.executeQuery("SELECT scope_id FROM jdi_catalog_v1 WHERE 1=0").close();
                s.executeQuery("SELECT digest FROM jdi_grant_v1 WHERE 1=0").close();
                s.executeQuery("SELECT rpm_limit FROM jdi_budget_v1 WHERE 1=0").close();
                s.executeQuery("SELECT expires_ms FROM jdi_permit_v1 WHERE 1=0").close();
                return new Health(true, "H2 " + c.getMetaData().getDatabaseProductVersion(), null, true, null);
            }
        }
        return DatabaseExtension.installed().inspect();
    }

    public record Health(boolean ready, String version, String pgvector, boolean migrated, String error) {
    }
}
