package dev.docindex.rag.adapters;

import dev.docindex.rag.EmbeddingModel;
import javax.sql.DataSource;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import static java.nio.charset.StandardCharsets.US_ASCII;

/** Host-owned, process-local credentials. Only the issuer receives the plaintext credential. */
public final class RagApiKeys {
    public record Issued(UUID id, String token) {
        @Override public String toString() { return "Issued[" + id + "]"; }
    }

    private record Grant(String tenant, String collection, JdbcRagIndex.Access access, Instant expiry,
                         byte[] digest) {}
    private final Map<UUID, Grant> grants = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final DataSource db;
    private final EmbeddingModel model;
    private final Clock clock;

    public RagApiKeys(DataSource db, EmbeddingModel model, Clock clock) {
        this.db = Objects.requireNonNull(db);
        this.model = Objects.requireNonNull(model);
        this.clock = Objects.requireNonNull(clock);
    }

    public Issued issue(String tenant, String collection, JdbcRagIndex.Access access, Instant expiry) {
        if (!expiry.isAfter(clock.instant())) throw new IllegalArgumentException("expired");
        // Validate scope before issuing a credential.
        new JdbcRagIndex(db, tenant, collection, model, access);
        var id = UUID.randomUUID();
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String token = id + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        var grant = new Grant(tenant, collection, access, expiry, digest(token));
        if (grants.putIfAbsent(id, grant) != null) throw new IllegalStateException("duplicate key id");
        return new Issued(id, token);
    }

    public void revoke(UUID id) { grants.remove(id); }
    public void purgeExpired() {
        var now = clock.instant();
        grants.entrySet().removeIf(entry -> !entry.getValue().expiry.isAfter(now));
    }

    private static byte[] digest(String token) {
        try { return MessageDigest.getInstance("SHA-256").digest(token.getBytes(US_ASCII)); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private boolean valid(UUID id, Grant grant) {
        return grant == grants.get(id) && grant.expiry.isAfter(clock.instant());
    }

    /** Recheck expiry and revocation even for handles bound before a key was revoked. */
    public JdbcRagIndex authenticate(String token) {
        if (token == null || token.length() != 80 || token.charAt(36) != '.') throw new SecurityException();
        UUID id;
        try { id = UUID.fromString(token.substring(0, 36)); }
        catch (IllegalArgumentException ignored) { throw new SecurityException(); }
        var grant = grants.get(id);
        if (grant == null || !MessageDigest.isEqual(grant.digest, digest(token)) || !valid(id, grant))
            throw new SecurityException();
        return new JdbcRagIndex(db, grant.tenant, grant.collection, model,
                (tenant, collection, source, action) -> valid(id, grant)
                        && grant.access.permits(tenant, collection, source, action));
    }
}
