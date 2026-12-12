import dev.docindex.app.JDocIndex;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.concurrent.Executor;
import javax.sql.DataSource;

public final class Consumer {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Consumer INPUT OUTPUT");
        try (var processor = JDocIndex.processor(JDocIndex.Options.defaults())) {
            System.out.println(processor.process(Path.of(args[0]), Path.of(args[1])));
        }
    }

    // Keep this handle for the lifetime of the application. Close it before the host pools.
    public static JDocIndex.WorkerRuntime startWorker(JDocIndex.Config config, DataSource pool,
                                                     HttpClient http, Executor jobs) throws IOException {
        var worker = JDocIndex.worker(config, pool, http, jobs);
        try {
            worker.start();
            return worker;
        } catch (IOException | RuntimeException | Error failure) {
            worker.close();
            throw failure;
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
