package dev.docindex.app.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Shared only by the JDBC engine and its PostgreSQL import adapter. */
public final class MigrationSql {
    private MigrationSql() {}

    public static PreparedStatement sql(Connection c, String statement, Object... args) throws SQLException {
        var s = c.prepareStatement(statement);
        try {
            s.setQueryTimeout(30);
            for (int i = 0; i < args.length; i++) s.setObject(i + 1, args[i]);
            return s;
        } catch (SQLException e) { s.close(); throw e; }
    }

    public static int update(Connection c, String query, Object... args) throws SQLException {
        try (var s = sql(c, query, args)) { return s.executeUpdate(); }
    }
}
