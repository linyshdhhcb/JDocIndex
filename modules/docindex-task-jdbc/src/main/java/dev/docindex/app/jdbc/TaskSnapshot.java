package dev.docindex.app.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;

/** Active bindings and their scope tag change in one transaction. */
public final class TaskSnapshot {
    private TaskSnapshot() {}

    public static String scope(String namespace, String collection) {
        return namespace.length() + ":" + namespace + collection.length() + ":" + collection;
    }

    public static void invalidate(Connection c, String scope) throws SQLException {
        dev.docindex.app.internal.MigrationSql.update(c, "MERGE INTO jdi_task_generation_v1 KEY(scope_id) VALUES(?,?)", scope, UUID.randomUUID());
    }

    public static UUID generation(Connection c, String scope) throws SQLException {
        try (var s = dev.docindex.app.internal.MigrationSql.sql(c, "SELECT tag FROM jdi_task_generation_v1 WHERE scope_id=?", scope);
             var rows = s.executeQuery()) {
            if (rows.next()) return rows.getObject(1, UUID.class);
        }
        // Legacy imports without a tag keep the content-derived identity until first publication.
        try (var s = dev.docindex.app.internal.MigrationSql.sql(c, """
                SELECT src,active_id FROM jdi_head_v1 WHERE scope_id=? AND active_id IS NOT NULL ORDER BY src
                """, scope); var rows = s.executeQuery()) {
            var hash = MessageDigest.getInstance("SHA-256");
            var buffer = ByteBuffer.allocate(20);
            while (rows.next()) {
                var source = rows.getString(1).getBytes(StandardCharsets.UTF_8);
                var job = rows.getObject(2, UUID.class);
                buffer.clear();
                buffer.putInt(source.length).putLong(job.getMostSignificantBits()).putLong(job.getLeastSignificantBits());
                hash.update(buffer.array());
                hash.update(source);
            }
            var result = ByteBuffer.wrap(hash.digest());
            return new UUID(result.getLong(), result.getLong());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
