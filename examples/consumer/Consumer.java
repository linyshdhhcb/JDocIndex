import dev.docindex.app.JDocIndex;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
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

    // Keep index open. Closing the returned subscription does not cancel the job.
    public static JDocIndex.Subscription observe(JDocIndex.DocumentIndexer index, UUID jobId) throws SQLException {
        var watch = index.subscribe(jobId, Duration.ofSeconds(1), progress -> {
            String chunks = progress.chunkCount() == 0 ? "pending"
                    : progress.completedChunks() + "/" + progress.chunkCount();
            System.out.printf("%s %s %s chunks=%s%n",
                    progress.jobId(), progress.status(), progress.stage(), chunks);
            if (progress.errorCode() != null) System.err.println(progress.errorCode());
        });
        watch.completion().whenComplete((ignored, error) -> {
            if (error != null) System.err.println("Job observation stopped: " + error.getClass().getSimpleName());
        });
        return watch;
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
