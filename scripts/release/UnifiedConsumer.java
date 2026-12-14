import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.app.JDocIndex;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.jdbc.JdbcRagKeys;
import org.h2.jdbcx.JdbcDataSource;
import java.net.URI;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;

/** Compile against the extracted H2 release only. Token passes through a private subprocess pipe. */
public class UnifiedConsumer {
    public static void main(String[] args) throws Exception {
        for (String name : List.of("org.postgresql.Driver", "org.flywaydb.core.Flyway",
                "dev.docindex.app.pg.PostgresTasks", "dev.docindex.app.pg.PostgresDatabase",
                "dev.docindex.store.postgres.PostgresOutbox", "dev.docindex.job.dbscheduler.DbSchedulerWorker",
                "com.pgvector.PGvector")) {
            try { Class.forName(name); throw new AssertionError("unexpected dependency " + name); }
            catch (ClassNotFoundException expected) {}
        }
        var db = new JdbcDataSource();
        db.setURL(System.getenv("DOCINDEX_JDBC_URL"));
        db.setUser(System.getenv("DOCINDEX_JDBC_USER"));
        db.setPassword(System.getenv("DOCINDEX_JDBC_PASSWORD"));
        var config = new JDocIndex.Config("local", Path.of(System.getenv("DOCINDEX_DATA_DIR")),
                URI.create("http://127.0.0.1:1"), "char-bigram-v1", JDocIndex.Options.defaults());
        try (var index = JDocIndex.openWithModel(config, db, EmbeddingModel.characterNgrams(512))) {
            var keys = index.jobKeys("docs");
            if (args[0].equals("revoke")) {
                if (!keys.revoke(UUID.fromString(args[1]))) throw new AssertionError();
                return;
            }
            var id = index.submit("docs", "manual", "once", Path.of(args[0])).jobId();
            var issued = keys.issue("local", "docs", new JdbcRagKeys.Policy(Set.of(JOB_QUERY),
                    Map.of("manual", Set.of(JOB_STATUS, JOB_SEARCH))), Instant.now().plusSeconds(300));
            System.out.println(id + " " + issued.id() + " " + issued.token());
        }
    }
}
