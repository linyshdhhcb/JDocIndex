import dev.docindex.app.JDocIndex;
import dev.docindex.app.jdbc.TaskSearch;
import dev.docindex.lucene.LiveLuceneIndex;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.SearchPlan;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import org.h2.jdbcx.JdbcConnectionPool;
import java.net.URI;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;

/** Only auto-approve the two trusted documents generated here. */
public class TenantSearch {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("jdi-example-");
        System.out.println("Temporary demo data: " + root);
        String url = "jdbc:h2:file:" + root.resolve("tasks");
        String password = UUID.randomUUID().toString();
        var model = EmbeddingModel.characterNgrams(128);
        var fixtures = Map.of("north", "5 bar", "south", "9 bar");
        for (boolean ingest : List.of(true, false)) {
            // Close and reopen the entire file database between ingestion and retrieval.
            var db = JdbcConnectionPool.create(url, "sa", password);
            try {
                if (ingest) JDocIndex.migrate(db);
                for (var tenant : fixtures.keySet()) {
                    var config = new JDocIndex.Config(tenant, root.resolve(tenant), URI.create("http://localhost"),
                            "local", JDocIndex.Options.defaults());
                    String expected = fixtures.get(tenant);
                    try (var host = JDocIndex.openWithModel(config, db, model)) {
                        if (ingest) {
                            host.createCollection("docs");
                            try (var worker = JDocIndex.workerWithModel(config, db, model)) {
                                worker.start();
                                var file = Files.writeString(root.resolve(tenant + ".txt"), "Pressure " + expected);
                                var id = host.submit("docs", "pump", "first", file).jobId();
                                await(host, id, "REVIEW_REQUIRED");
                                host.review(id, host.getJob(id).qualityReportSha256(), "demo", id.toString(), true, "fixture");
                                await(host, id, "PUBLISHED");
                            }
                        } else {
                            try (var projection = LiveLuceneIndex.tasks(db, tenant, "docs", root.resolve("ann-" + tenant))) {
                                projection.refresh();
                                if (projection.indexedChunks() != 1) throw new AssertionError("unexpected chunk count");
                                host.projection("docs", projection);
                                verify(host, tenant, expected);
                            }
                        }
                    }
                }
            } finally { db.dispose(); }
        }
    }

    static void await(JDocIndex.DocumentIndexer index, UUID id, String expected) throws Exception {
        long start = System.nanoTime();
        while (!expected.equals(index.getJob(id).status())) {
            if (System.nanoTime() - start > 90_000_000_000L) throw new IllegalStateException(expected);
            Thread.sleep(100);
        }
    }

    static void verify(JDocIndex.DocumentIndexer host, String tenant, String expected) throws Exception {
        var keys = host.jobKeys("docs");
        var grant = keys.issue(tenant, "docs", new JdbcRagKeys.Policy(Set.of(JOB_QUERY),
                Map.of("pump", Set.of(JOB_SEARCH))), Instant.now().plusSeconds(90));
        try (var reader = host.authorized("docs", grant.token())) {
            if (!reader.search("docs", "pressure", 1).getFirst().content().contains(expected))
                throw new AssertionError("vector search");
            var plan = new TaskSearch.Options(new SearchPlan(1, 10, .8, true, .95, 1),
                    1, 1, List.of("bar"), new TaskSearch.Filter(List.of("pump"), 1, 1));
            var result = reader.advanced("docs", "pressure", plan, null).getFirst();
            if (!result.hit().content().contains(expected) || result.trace().size() < 2)
                throw new AssertionError("advanced search");
            if (!keys.revoke(grant.id())) throw new AssertionError("revoke");
            try {
                reader.search("docs", "pressure", 1);
                throw new AssertionError("revoked grant accepted");
            } catch (SecurityException denied) {
                System.out.println(tenant + " verified");
            }
        }
    }
}
