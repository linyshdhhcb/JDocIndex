package dev.docindex.rag.jdbc;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.jdbc.JdbcRagIndex.Action;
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
            s.execute("""
                    CREATE TABLE IF NOT EXISTS jdi_budget_v1 (
                      scope_id CHAR(64) PRIMARY KEY, start_ms BIGINT NOT NULL, used_count INTEGER NOT NULL,
                      concurrency_limit INTEGER, rpm_limit INTEGER)
                    """);
            s.execute("""
                    CREATE TABLE IF NOT EXISTS jdi_permit_v1 (
                      scope_id CHAR(64) NOT NULL, permit_id UUID NOT NULL, expires_ms BIGINT NOT NULL,
                      PRIMARY KEY(scope_id,permit_id))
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
            s.setString(6, AdapterJson.JSON.writeValueAsString(policy));
            s.setObject(7, end);
            s.setObject(8, end);
            if (s.executeUpdate() != 1) throw new IllegalArgumentException("expired");
            if (!c.getAutoCommit()) c.commit();
        }
        return new RagApiKeys.Issued(id, token);
    }

    public boolean revoke(String tenant, String collection, UUID id) throws SQLException {
        try (var c = db.getConnection(); var s = statement(c, """
                UPDATE jdi_grant_v1 SET revoked_at=CURRENT_TIMESTAMP WHERE tenant=? AND collection_name=?
                AND id=? AND revoked_at IS NULL
                """, tenant, collection, id)) {
            boolean changed = s.executeUpdate() == 1;
            if (!c.getAutoCommit()) c.commit();
            return changed;
        }
    }

    public Map<String,Object> audit(String tenant, String collection) throws SQLException {
        var result = new LinkedHashMap<String,Object>();
        try (var c = db.getConnection(); var q = statement(c, """
                SELECT id, issued_at, expires_at, revoked_at FROM jdi_grant_v1 WHERE tenant=? AND collection_name=?
                ORDER BY issued_at DESC, id LIMIT 100
                """, tenant, collection); var rows = q.executeQuery()) {
            var grants = new ArrayList<Map<String,String>>();
            while (rows.next()) grants.add(Map.of("id", rows.getString(1), "issued", rows.getString(2),
                    "expires", rows.getString(3), "revoked", Objects.toString(rows.getString(4), "")));
            result.put("grants", grants);
            try (var s = statement(c, "SELECT concurrency_limit,rpm_limit FROM jdi_budget_v1 WHERE scope_id=?",
                    digest(tenant.length() + ":" + tenant + collection)); var row = s.executeQuery()) {
                if (row.next()) {
                    result.put("concurrency", row.getObject(1));
                    result.put("rpm", row.getObject(2));
                }
            }
        }
        return result;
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
                return new Grant(r.getString(1), r.getString(2), AdapterJson.JSON.readValue(r.getString(3), Policy.class));
            }
        }
    }

    /** Revalidate on the caller's own database transaction, retaining only the token digest. */
    public final class Session {
        public Permit reserve(String tenant, String collection, int concurrent, int rpm) throws SQLException {
            return reserve(tenant, collection, concurrent, rpm, 1);
        }

        public Permit reserve(String tenant, String collection, int concurrent, int rpm, int cost) throws SQLException {
            return budget(db, null, this, tenant, collection, concurrent, rpm, cost);
        }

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

    /** Override replica defaults consistently. Zero means unlimited. */
    public void configureQuota(String tenant, String collection, int concurrent, int rpm) throws SQLException {
        budget(db, digest(tenant.length() + ":" + tenant + collection), null, tenant, collection, concurrent, rpm, 1);
    }

    public void configureTenant(String tenant, int concurrent, int rpm) throws SQLException {
        budget(db, digest("tenant:" + tenant), null, tenant, "", concurrent, rpm, 1);
    }

    public void configureCredential(String tenant, UUID principal, int concurrent, int rpm) throws SQLException {
        budget(db, digest("principal:" + tenant + ":" + principal), null, tenant, "", concurrent, rpm, 1);
    }

    public static int operationCost(String operation) {
        int units = Integer.parseInt(System.getenv().getOrDefault("DOCINDEX_COST_" + operation, "1"));
        if (units < 1 || units > 1000000) throw new IllegalArgumentException("invalid request cost");
        return units;
    }

    private static PreparedStatement statement(Connection c, String sql, Object... args) throws SQLException {
        var s = c.prepareStatement(sql);
        try {
            s.setQueryTimeout(10);
            for (int i = 0; i < args.length; i++) s.setObject(i + 1, args[i]);
            return s;
        } catch (SQLException failure) { s.close(); throw failure; }
    }

    private static long now(Connection c) throws SQLException {
        boolean pg = c.getMetaData().getDatabaseProductName().equals("PostgreSQL");
        try (var s = statement(c, pg ? "SELECT clock_timestamp()" : "SELECT CURRENT_TIMESTAMP"); var r = s.executeQuery()) {
            r.next();
            return r.getTimestamp(1).getTime();
        }
    }

    public static final class Permit implements AutoCloseable {
        private final DataSource db;
        private Permit parent;
        private final String scope;
        private final UUID id;
        private Permit(DataSource db, String scope, UUID id) { this.db = db; this.scope = scope; this.id = id; }
        public boolean belongsTo(DataSource source) { return source == db; }

        /** Hold the permit row through commit. Expired leases cannot be reused by late writers. */
        public void fence(Connection c) throws SQLException {
            if (parent != null) parent.fence(c);
            if (id == null) return;
            if (c.getAutoCommit()) throw new SQLException("Lease requires a transaction");
            try (var s = statement(c, "SELECT expires_ms FROM jdi_permit_v1 WHERE scope_id=? AND permit_id=? FOR UPDATE",
                    scope, id); var rows = s.executeQuery()) {
                if (!rows.next() || rows.getLong(1) <= now(c)) throw new SQLException("Collection lease expired", "53000");
            }
        }

        public boolean leased() { return id != null || parent != null && parent.leased(); }
        public boolean renew() throws SQLException {
            if (parent != null && !parent.renew()) return false;
            if (id == null) return true;
            try (var c = db.getConnection()) {
                long time = now(c);
                try (var s = statement(c, """
                        UPDATE jdi_permit_v1 SET expires_ms=? WHERE scope_id=? AND permit_id=? AND expires_ms>?
                        """, time + 90000, scope, id, time)) {
                    boolean active = s.executeUpdate() == 1;
                    if (!c.getAutoCommit()) c.commit();
                    return active;
                }
            }
        }
        @Override public void close() throws SQLException {
            try (var outer = parent) { release(); }
        }
        private void release() throws SQLException {
            if (id == null) return;
            try (var c = db.getConnection();
                 var s = statement(c, "DELETE FROM jdi_permit_v1 WHERE scope_id=? AND permit_id=?", scope, id)) {
                s.executeUpdate();
                if (!c.getAutoCommit()) c.commit();
            }
        }
    }

    /** Trusted task callers share the same quota without impersonating a grant. */
    public static Permit reserveHost(DataSource db, String tenant, String collection, int concurrent, int rpm)
            throws SQLException {
        return reserveHost(db, tenant, collection, concurrent, rpm, 1);
    }

    public static Permit reserveHost(DataSource db, String tenant, String collection, int concurrent, int rpm, int cost)
            throws SQLException {
        return budget(db, null, null, tenant, collection, concurrent, rpm, cost);
    }

    /** Copy the persistent quota in the caller's frozen source and destination transactions. */
    public static void transferQuota(Connection source, Connection target, String tenant, String collection)
            throws SQLException {
        String scope = digest(tenant.length() + ":" + tenant + collection);
        try (var query = statement(source, "SELECT * FROM jdi_budget_v1 WHERE scope_id=?", scope);
             var row = query.executeQuery()) {
            if (!row.next()) return;
            String queryText = "INSERT INTO jdi_budget_v1 VALUES (?,?,?,?,?)";
            if ("PostgreSQL".equals(target.getMetaData().getDatabaseProductName())) {
                queryText += """
                         ON CONFLICT(scope_id) DO UPDATE SET
                         start_ms=greatest(jdi_budget_v1.start_ms,excluded.start_ms),
                         used_count=CASE WHEN jdi_budget_v1.start_ms=excluded.start_ms
                              THEN greatest(jdi_budget_v1.used_count,excluded.used_count)
                              WHEN jdi_budget_v1.start_ms>excluded.start_ms THEN jdi_budget_v1.used_count
                              ELSE excluded.used_count END
                         WHERE jdi_budget_v1.concurrency_limit IS NOT DISTINCT FROM excluded.concurrency_limit
                           AND jdi_budget_v1.rpm_limit IS NOT DISTINCT FROM excluded.rpm_limit
                        """;
            }
            try (var insert = statement(target, queryText, scope,
                  row.getLong("start_ms"), row.getInt("used_count"), row.getObject("concurrency_limit"),
                  row.getObject("rpm_limit"))) {
              if (insert.executeUpdate() != 1) throw new SQLException("Conflicting replica quota");
            }
        }
    }

    private static Permit budget(DataSource db, String configured, Session session, String tenant,
                                 String collection, int concurrent, int rpm, int cost) throws SQLException {
        if (cost < 1 || cost > 1000000) throw new IllegalArgumentException("request cost");
        if (concurrent < 0 || concurrent > 1024 || rpm < 0 || rpm > 1000000)
            throw new IllegalArgumentException("collection quota");
        String scope = digest(tenant.length() + ":" + tenant + collection);
        for (int attempt = 0; ; attempt++) {
            try (var c = db.getConnection()) {
                c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                c.setAutoCommit(false);
                try {
                    if (session != null) session.verify(c, tenant, collection);
                    Permit permit;
                    if (configured != null) {
                        permit = lockedBudget(db, c, configured, true, concurrent, rpm, 1);
                    } else {
                        // Consistent order and a single transaction. Rejection never consumes upstream units.
                        var total = lockedBudget(db, c, digest("tenant:" + tenant), false, 0, 0, cost);
                        if (total == null) { c.rollback(); return null; }
                        permit = lockedBudget(db, c, scope, false, concurrent, rpm, cost);
                        if (permit == null) { c.rollback(); return null; }
                        permit.parent = total;
                        if (session != null) {
                            var individual = lockedBudget(db, c, digest("principal:" + tenant + ":" + session.principal()),
                                    false, 0, 0, cost);
                            if (individual == null) { c.rollback(); return null; }
                            individual.parent = permit;
                            permit = individual;
                        }
                    }
                    c.commit();
                    return permit;
                } catch (SQLException | RuntimeException failure) {
                    c.rollback();
                    throw failure;
                }
            } catch (SQLException conflict) {
                if (attempt >= 3 || !"23505".equals(conflict.getSQLState())) throw conflict;
            }
        }
    }

    private static Permit lockedBudget(DataSource db, Connection c, String scope, boolean configure, int concurrent, int rpm, int cost)
            throws SQLException {
        long start = 0;
        int used = 0;
        try (var s = statement(c, "SELECT * FROM jdi_budget_v1 WHERE scope_id=? FOR UPDATE", scope);
             var rows = s.executeQuery()) {
            if (rows.next()) {
                start = rows.getLong("start_ms");
                used = rows.getInt("used_count");
                if (rows.getObject("rpm_limit") != null && !configure) {
                    concurrent = rows.getInt("concurrency_limit");
                    rpm = rows.getInt("rpm_limit");
                }
            } else {
                if (!configure && concurrent == 0 && rpm == 0) return new Permit(db, scope, null);
                try (var insert = statement(c, "INSERT INTO jdi_budget_v1 VALUES (?,0,0,NULL,NULL)", scope)) {
                    insert.executeUpdate();
                }
            }
        }
        if (configure) {
            try (var s = statement(c, "UPDATE jdi_budget_v1 SET concurrency_limit=?,rpm_limit=? WHERE scope_id=?",
                    concurrent, rpm, scope)) { s.executeUpdate(); }
            return null;
        }
        if (rpm == 0 && concurrent == 0) return new Permit(db, scope, null);
        long time = now(c);
        if (time - start >= 60000) { start = time; used = 0; }
        if (rpm > 0 && used > rpm - cost) return null;
        UUID id = null;
        if (concurrent > 0) {
            try (var s = statement(c, "DELETE FROM jdi_permit_v1 WHERE scope_id=? AND expires_ms<=?", scope, time)) {
                s.executeUpdate();
            }
            try (var s = statement(c, "SELECT COUNT(*) FROM jdi_permit_v1 WHERE scope_id=?", scope);
                 var rows = s.executeQuery()) {
                rows.next();
                if (rows.getInt(1) >= concurrent) return null;
            }
            id = UUID.randomUUID();
            try (var s = statement(c, "INSERT INTO jdi_permit_v1 VALUES (?,?,?)", scope, id, time + 90000)) {
                s.executeUpdate();
            }
        }
        if (rpm > 0) {
            try (var s = statement(c, "UPDATE jdi_budget_v1 SET start_ms=?,used_count=? WHERE scope_id=?",
                    start, used + cost, scope)) { s.executeUpdate(); }
        }
        return new Permit(db, scope, id);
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
