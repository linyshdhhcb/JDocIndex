import dev.docindex.app.JDocIndex;
import dev.docindex.rag.EmbeddingModel;
import org.h2.jdbcx.JdbcDataSource;
import java.nio.file.*;
import java.util.Comparator;

/** Run with H2 and the SDK on a classpath excluding the PostgreSQL and scheduler modules. */
public class PortableJobs {
    public static void main(String[] args) throws Exception {
        for (var name : new String[]{"org.postgresql.Driver", "dev.docindex.store.postgres.PostgresIndexWork",
                "dev.docindex.job.dbscheduler.DbSchedulerWorker"}) {
            try { Class.forName(name); throw new AssertionError("unexpected dependency " + name); }
            catch (ClassNotFoundException expected) { }
        }
        var root = Files.createTempDirectory("jdi-portable");
        try {
            var data = new JdbcDataSource();
            data.setURL("jdbc:h2:file:" + root.resolve("jobs"));
            JDocIndex.migrateJobs(data);
            var jobs = JDocIndex.jobs(data, root, "tenant", "books", JDocIndex.Options.defaults(),
                    EmbeddingModel.characterNgrams(128));
            var input = Files.writeString(root.resolve("manual.txt"), "Pump pressure is 001.50 bar.");
            var id = jobs.submit("manual", "first", input);
            if (!jobs.runNext() || !jobs.review(id, jobs.status(id).qualityHash(), "tester", true)
                    || !jobs.runNext() || !jobs.search("pressure", 1).getFirst().chunk().text().contains("001.50"))
                throw new AssertionError("missing approved evidence");
            System.out.println("H2 native Xberg review, publication and search passed without PostgreSQL modules");
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
