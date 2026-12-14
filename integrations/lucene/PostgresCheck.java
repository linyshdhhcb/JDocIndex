import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.app.JDocIndex;
import dev.docindex.lucene.LuceneProjection;
import dev.docindex.rag.*;
import dev.docindex.rag.adapters.*;
import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;
import org.postgresql.ds.PGSimpleDataSource;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Uses a fresh schema on the test server, never the application search path. */
class PostgresCheck {
    public static void main(String[] args) throws Exception {
        var db = new PGSimpleDataSource();
        db.setURL(Objects.requireNonNull(System.getenv("DOCINDEX_TEST_JDBC_URL")));
        db.setUser(System.getenv("DOCINDEX_TEST_JDBC_USER"));
        db.setPassword(System.getenv("DOCINDEX_TEST_JDBC_PASSWORD"));
        String schema = "check_" + UUID.randomUUID().toString().replace("-", "");
        try (var admin = db.getConnection(); var ddl = admin.createStatement()) {
            ddl.execute("CREATE SCHEMA " + schema);
            try {
                db.setCurrentSchema(schema);
                check(db);
            } finally {
                ddl.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    static void check(PGSimpleDataSource db) throws Exception {
        JdbcRagKeys.install(db);
        JdbcRagIndex.install(db);
        JDocIndex.migrateJobs(db);
        var model = EmbeddingModel.characterNgrams(128);
        var keys = new JdbcRagKeys(db, model);
        var issued = keys.issue("tenant", "books", new JdbcRagKeys.Policy(Set.of(QUERY, JOB_QUERY),
                Map.of("manual", Set.of(SEARCH, PUT, JOB_SUBMIT, JOB_STATUS, JOB_REVIEW, JOB_SEARCH))),
                Instant.now().plusSeconds(300));
        var client = new JdbcRagKeys(db, model).authenticate(issued.token());
        var root = Files.createTempDirectory("jdi-pg-check");
        try {
            var jobs = JDocIndex.jobs(db, root, "tenant", "books", JDocIndex.Options.defaults(), model);
            var bound = jobs.authorized(issued.token());
            var file = Files.writeString(root.resolve("manual.txt"), "Pump pressure is 1.5 bar.");
            var id = bound.submit("manual", "first", file);
            if (!jobs.runNext() || !bound.review(id, bound.status(id).qualityHash(), "test", true)
                    || !jobs.runNext() || !bound.search("pressure", 1).getFirst().job().equals(id))
                throw new AssertionError("job publication");
            var split = Splitters.recursive(16);
            client.put("manual", 1, "Pump pressure is 1.5 bar. ".repeat(1000), split);
            var dir = root.resolve("snapshot");
            LuceneProjection.build(db, client.scopeId(), dir);
            try (var projection = new LuceneProjection(dir)) {
                var fast = client.accelerated(projection);
                if (fast.search("pressure", 10).size() != 10) throw new AssertionError();
                client.put("manual", 2, "Replaced", split);
                if (!fast.search("pressure", 1).getFirst().passage().text().equals("Replaced"))
                    throw new AssertionError("stale projection");
                if (!keys.revoke(issued.id())) throw new AssertionError();
                try { fast.search("pressure", 1); throw new AssertionError(); }
                catch (SecurityException expected) {}
                try { bound.status(id); throw new AssertionError(); }
                catch (SecurityException expected) {}
            }
            System.out.println("PostgreSQL jobs, grants, snapshot and revocation passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
