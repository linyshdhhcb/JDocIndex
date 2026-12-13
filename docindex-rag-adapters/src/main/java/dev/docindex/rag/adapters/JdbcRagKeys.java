package dev.docindex.rag.adapters;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.adapters.JdbcRagIndex.Action;
import javax.sql.DataSource;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.*;
import java.time.*;
import java.util.*;

/** Shared issuer and verifier. All replicas read the same authoritative database, without a local grant cache. */
public final class JdbcRagKeys {
    private final DataSource db;
    private final EmbeddingModel model;
    private final SecureRandom random = new SecureRandom();

    public JdbcRagKeys(DataSource db, EmbeddingModel model) {
        this.db = Objects.requireNonNull(db);
        this.model = Objects.requireNonNull(model);
    }

    public static void install(DataSource db) throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement()) {
            s.setQueryTimeout(15);
            s.execute("""
                    CREATE TABLE IF NOT EXISTS jdi_grant_v1 (
                      id UUID PRIMARY KEY, digest CHAR(64) NOT NULL UNIQUE,
                      tenant VARCHAR(512) NOT NULL, collection_name VARCHAR(512) NOT NULL,
                      model_hash CHAR(64) NOT NULL, policy TEXT NOT NULL,
                      issued_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
                      expires_at TIMESTAMP WITH TIME ZONE NOT NULL, revoked_at TIMESTAMP WITH TIME ZONE)
                    """);
            if (!c.getAutoCommit()) c.commit();
        }
    }

    public record Policy(Set<Action> defaults, Map<String, Set<Action>> overrides) {
        public Policy {
            defaults = Set.copyOf(defaults);
            var copy = new HashMap<String, Set<Action>>();
            overrides.forEach((key, actions) -> {
                if (key.isBlank() || key.length() > 512 || actions.contains(Action.QUERY) || actions.contains(Action.JOB_QUERY))
                    throw new IllegalArgumentException("invalid source grant");
                copy.put(key, Set.copyOf(actions));
            });
            if (copy.size() > 4096) throw new IllegalArgumentException("too many overrides");
            overrides = Map.copyOf(copy);
        }
        public boolean permits(String source, Action action) {
            return (action == Action.QUERY || action == Action.JOB_QUERY ? defaults : overrides.getOrDefault(source, defaults)).contains(action);
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private String profile() { return digest(model.dimensions() + ":" + model.identity()); }

    public RagApiKeys.Issued issue(String tenant, String collection, Policy policy, Instant expiry)
            throws SQLException, IOException {
        new JdbcRagIndex(db, tenant, collection, model, (t, c, s, a) -> false);
        Objects.requireNonNull(policy);
        var id = UUID.randomUUID();
        var bytes = new byte[32];
        random.nextBytes(bytes);
        String token = id + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var end = expiry.atOffset(ZoneOffset.UTC);
        try (var c = db.getConnection(); var s = c.prepareStatement("""
                INSERT INTO jdi_grant_v1(id,digest,tenant,collection_name,model_hash,policy,expires_at)
                SELECT ?,?,?,?,?,?,? WHERE CURRENT_TIMESTAMP < ?
                """)) {
            s.setQueryTimeout(10);
            s.setObject(1, id);
            s.setString(2, digest(token));
            s.setString(3, tenant);
            s.setString(4, collection);
            s.setString(5, profile());
            s.setString(6, JsonEndpoint.JSON.writeValueAsString(policy));
            s.setObject(7, end);
            s.setObject(8, end);
            if (s.executeUpdate() != 1) throw new IllegalArgumentException("expired");
            if (!c.getAutoCommit()) c.commit();
        }
        return new RagApiKeys.Issued(id, token);
    }

    public boolean revoke(UUID id) throws SQLException {
        try (var c = db.getConnection(); var s = c.prepareStatement(
                "UPDATE jdi_grant_v1 SET revoked_at=CURRENT_TIMESTAMP WHERE id=? AND revoked_at IS NULL")) {
            s.setQueryTimeout(10);
            s.setObject(1, id);
            boolean revoked = s.executeUpdate() == 1;
            if (!c.getAutoCommit()) c.commit();
            return revoked;
        }
    }

    private record Grant(String tenant, String collection, Policy policy) {}

    private Grant read(Connection c, String hash) throws SQLException, IOException {
        try (var s = c.prepareStatement("""
                SELECT tenant,collection_name,policy FROM jdi_grant_v1
                WHERE digest=? AND model_hash=? AND revoked_at IS NULL AND expires_at>CURRENT_TIMESTAMP
                """)) {
            s.setQueryTimeout(5);
            s.setString(1, hash);
            s.setString(2, profile());
            try (var r = s.executeQuery()) {
                if (!r.next()) throw new SecurityException("invalid or expired credential");
                return new Grant(r.getString(1), r.getString(2), JsonEndpoint.JSON.readValue(r.getString(3), Policy.class));
            }
        }
    }

    /** Revalidate on the caller's own database transaction, retaining only the token digest. */
    public final class Session {
        private final String hash;
        private final UUID principal;
        private Session(String token) {
            if (token == null || token.length() != 80) throw new SecurityException("invalid credential");
            hash = digest(token);
            try { principal = UUID.fromString(token.substring(0, 36)); }
            catch (IllegalArgumentException invalid) { throw new SecurityException("invalid credential"); }
        }

        public UUID principal() { return principal; }

        public Policy verify(Connection c, String tenant, String collection) throws SQLException {
            try {
                Grant grant = read(c, hash);
                if (!grant.tenant.equals(tenant) || !grant.collection.equals(collection))
                    throw new SecurityException("wrong job scope");
                return grant.policy;
            } catch (IOException invalid) {
                throw new SQLException("invalid stored grant", "28000");
            }
        }
    }

    public Session session(String token) { return new Session(token); }

    public JdbcRagIndex authenticate(String token) {
        if (token == null || token.length() != 80) throw new SecurityException("invalid credential");
        String hash = digest(token);
        try (var c = db.getConnection()) {
            Grant grant = read(c, hash);
            return new JdbcRagIndex(db, grant.tenant, grant.collection, model,
                    (t, name, source, action) -> grant.policy.permits(source, action), connection -> {
                        if (!grant.equals(read(connection, hash))) throw new SecurityException("grant changed");
                    });
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("authorization unavailable", e);
        }
    }
}
