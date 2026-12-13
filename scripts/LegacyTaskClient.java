import dev.docindex.app.JDocIndex;
import dev.docindex.rag.EmbeddingModel;
import org.h2.jdbcx.JdbcDataSource;
import java.net.URI;
import java.nio.file.*;
import java.util.UUID;

/** Compile against the earlier full SDK, then run these same class files using only the H2 ZIP. */
public class LegacyTaskClient {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath();
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("legacy"));
        JDocIndex.migrate(db);
        var cfg = new JDocIndex.Config("tenant", root, URI.create("http://localhost"),
                "char-bigram-v1", JDocIndex.Options.defaults());
        var model = EmbeddingModel.characterNgrams(512);
        try (var index = JDocIndex.openWithModel(cfg, db, model);
             var worker = JDocIndex.workerWithModel(cfg, db, model)) {
            var file = Files.writeString(root.resolve("legacy.txt"), "Legacy discharge pressure 18 bar");
            if (!index.createCollection("docs").name().equals("docs")) throw new AssertionError();
            var id = index.submit("docs", "paper", "submit", file).jobId();
            worker.start();
            await(index, id, "REVIEW_REQUIRED");
            var hash = index.getJob(id).qualityReportSha256();
            if (!id.equals(index.review(id, hash, "admin", "review", true, "ok").jobId())) throw new AssertionError();
            await(index, id, "PUBLISHED");
            if (!index.search("docs", "pressure", 1).getFirst().content().contains("18 bar")) throw new AssertionError();
            if (!index.delete("docs", "paper", "delete").status().equals("DELETED")) throw new AssertionError();
            if (!index.search("docs", "pressure", 1).isEmpty()) throw new AssertionError();
        }
        System.out.println("PASS: previously compiled task client");
    }

    static void await(JDocIndex.DocumentIndexer index, UUID id, String target) throws Exception {
        for (int n = 0; n < 300; n++) {
            if (index.getJob(id).status().equals(target)) return;
            Thread.sleep(200);
        }
        throw new AssertionError(index.getJob(id).status());
    }
}
