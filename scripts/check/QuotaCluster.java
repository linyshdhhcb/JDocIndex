import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import org.postgresql.ds.PGSimpleDataSource;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Run only on a disposable database. A child that wins deliberately exits without releasing its permit. */
public class QuotaCluster {
    private static final String COLLECTION = "lease-check";

    public static void main(String[] args) throws Exception {
        var db = new PGSimpleDataSource();
        db.setUrl(Objects.requireNonNull(System.getenv("DOCINDEX_TEST_JDBC_URL")));
        db.setUser(Objects.requireNonNull(System.getenv("DOCINDEX_TEST_JDBC_USER")));
        db.setPassword(Objects.requireNonNull(System.getenv("DOCINDEX_TEST_JDBC_PASSWORD")));
        db.setConnectTimeout(5);
        db.setSocketTimeout(15);
        var keys = new JdbcRagKeys(db, EmbeddingModel.characterNgrams(64));
        if (args.length == 1) {
            var in = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
            var token = in.readLine();
            System.out.println(keys.session(token).reserve(args[0], COLLECTION, 0, 0) == null ? "limited" : "acquired");
            return;
        }
        if (!"true".equals(System.getenv("JDI_DISPOSABLE_DATABASE")))
            throw new IllegalStateException("An isolated database is required");
        JdbcRagIndex.install(db);
        JdbcRagKeys.install(db);
        String ns = UUID.randomUUID().toString();
        keys.configureQuota(ns, COLLECTION, 2, 2);
        var grant = keys.issue(ns, COLLECTION, new JdbcRagKeys.Policy(Set.of(JdbcRagIndex.Action.QUERY),
                Map.of()), Instant.now().plusSeconds(300));
        var children = new ArrayList<Process>();
        try {
            for (int i = 0; i < 8; i++) {
                var cmd = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Xmx96m", "-cp", System.getProperty("java.class.path"), "QuotaCluster", ns);
                children.add(cmd.redirectError(ProcessBuilder.Redirect.INHERIT).start());
            }
            for (var child : children) {
                try (var stdin = child.outputWriter()) { stdin.write(grant.token() + "\n"); }
            }
            int accepted = 0;
            for (var child : children) {
                if (!child.waitFor(30, TimeUnit.SECONDS) || child.exitValue() != 0)
                    throw new AssertionError("replica failed");
                switch (child.inputReader().readLine()) {
                    case "acquired" -> accepted++;
                    case "limited" -> {}
                    default -> throw new AssertionError("unexpected response");
                }
            }
            if (accepted != 2) throw new AssertionError("wrong number admitted: " + accepted);
            System.out.println("8 processes, 2 admitted, 6 rejected");
            var session = keys.session(grant.token());
            keys.configureQuota(ns, COLLECTION, 2, 0);
            if (session.reserve(ns, COLLECTION, 0, 0) != null) throw new AssertionError("lost leases");
            long start = System.nanoTime();
            while (true) {
                Thread.sleep(2000);
                try (var permit = session.reserve(ns, COLLECTION, 0, 0)) {
                    long waited = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
                    if (waited > 115) throw new AssertionError("lease not reclaimed");
                    if (permit == null) continue;
                    if (waited < 55 || !permit.renew()) throw new AssertionError("early expiry or renewal failure");
                    System.out.println("Abandoned lease reclaimed and renewed after " + waited + " s");
                    break;
                }
            }
            keys.configureQuota(ns, COLLECTION, 2, 2);
            try (var first = session.reserve(ns, COLLECTION, 0, 0);
                 var second = session.reserve(ns, COLLECTION, 0, 0)) {
                if (first == null || second == null) throw new AssertionError("window failed to reset");
            }
            if (session.reserve(ns, COLLECTION, 0, 0) != null) throw new AssertionError("minute budget exceeded");
            System.out.println("Real fixed-window reset passed");
        } finally {
            for (var child : children) if (child.isAlive()) child.destroyForcibly();
            keys.revoke(grant.id());
        }
    }
}
