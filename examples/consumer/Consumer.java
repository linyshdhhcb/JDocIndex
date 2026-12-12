import dev.docindex.app.JDocIndex;
import java.net.http.HttpClient;
import java.nio.file.Path;
import javax.sql.DataSource;

public final class Consumer {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Consumer INPUT OUTPUT");
        try (var processor = JDocIndex.processor(JDocIndex.Options.defaults())) {
            System.out.println(processor.process(Path.of(args[0]), Path.of(args[1])));
        }
    }

    // Host supplies a migrated pool, an existing collection and a long-lived HTTP client.
    // A separately managed worker handles publication, possibly in another process.
    public static void submit(JDocIndex.Config config, DataSource pool, HttpClient http,
                              String sourceKey, String requestId, Path file) throws Exception {
        try (var index = JDocIndex.open(config, pool, http)) {
            System.out.println(index.submit("docs", sourceKey, requestId, file));
        }
    }
}
