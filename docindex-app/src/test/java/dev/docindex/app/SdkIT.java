package dev.docindex.app;

import dev.docindex.api.ReviewPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.extension.ExtendWith(IsolatedIndexDatabase.class)
class SdkIT {
    @TempDir Path root;

    @Test void parseAloneNeedsNoDatabaseOrModel() throws Exception {
        Path source = Files.writeString(root.resolve("manual.txt"), "Valve pressure 001.50 bar");
        var processor = JDocIndex.processor(JDocIndex.Options.defaults());
        try (processor) {
            Path result = processor.parse(source, root.resolve("解析"));
            assertTrue(Files.readString(result.resolve("document.md")).contains("001.50 bar"));
            assertTrue(Files.exists(result.resolve("parsed.json")));
            assertFalse(Files.exists(result.resolve("cleaned.json")));
            assertFalse(Files.exists(result.resolve("chunks.jsonl")));
        }
        assertThrows(IllegalStateException.class, () -> processor.parse(source, root));
    }

    @Test void borrowingAnExecutorIsLazyAndRequiresALivePoolAtStart() throws Exception {
        Path data = root.resolve("unused");
        var config = new JDocIndex.Config("sdk", data, URI.create("http://127.0.0.1:1"), "offline",
                JDocIndex.Options.defaults());
        var db = new org.postgresql.ds.PGSimpleDataSource();
        try (var transport = HttpClient.newHttpClient(); var pool = Executors.newSingleThreadExecutor()) {
            assertThrows(NullPointerException.class, () -> JDocIndex.worker(config, db, transport, null));
            try (var worker = JDocIndex.worker(config, db, transport,
                    task -> fail("Construction or close submitted a job"))) {
                assertFalse(Files.exists(data));
            }
            try (var worker = JDocIndex.worker(config, db, transport, pool)) {
                pool.shutdown();
                assertThrows(IllegalStateException.class, worker::start);
            }
            assertFalse(Files.exists(data));
        }
    }

    @Test void lazyConstructionAndSynchronousProcessingNeedNoServices() throws Exception {
        Path data = root.resolve("中文 目录");
        var config = new JDocIndex.Config("sdk", data, URI.create("http://127.0.0.1:1"), "offline",
                JDocIndex.Options.defaults());
        var db = new org.postgresql.ds.PGSimpleDataSource();
        db.setUrl("jdbc:postgresql://127.0.0.1:1/nonexistent");
        try (var transport = HttpClient.newHttpClient()) {
            try (var index = JDocIndex.open(config, db, transport);
                 var runtime = JDocIndex.worker(config, db, transport)) {
                assertFalse(Files.exists(data));
            }
            assertFalse(transport.isTerminated());
        }
        var closed = new AtomicBoolean();
        try (var processor = JDocIndex.processor(config.options())) {
            Path result = processor.process("sample.txt", () -> new ByteArrayInputStream("001.50 bar".getBytes()) {
                public void close() { closed.set(true); }
            }, data);
            assertTrue(closed.get());
            assertTrue(Files.readString(result.resolve("document.md")).contains("001.50 bar"));
            assertTrue(Files.isRegularFile(result.resolve("manifest.json")));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named="DOCINDEX_TEST_JDBC_URL", matches=".+")
    @EnabledIfEnvironmentVariable(named="DOCINDEX_TEST_OLLAMA_MODEL", matches=".+")
    void indexesOnHostPoolAndKeepsAllBorrowedResourcesUsable() throws Exception {
        var db = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(db);
        var config = new JDocIndex.Config("test-" + UUID.randomUUID(), root,
                URI.create(System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL","http://127.0.0.1:11434")),
                System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"),
                new JDocIndex.Options(2048, ReviewPolicy.ALLOW_UNPAGED, null, "eng", false));
        try (var transport = HttpClient.newHttpClient();
             var pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>())) {
            try (var index = JDocIndex.open(config, db, transport);
                 var worker = JDocIndex.worker(config, db, transport, pool)) {
                assertEquals(0, pool.getTaskCount());
                index.createCollection("docs");
                var input = Files.writeString(root.resolve("valve.txt"), "Valve 001.50 bar");
                var job = index.submit("docs","valve","new",input).jobId();
                assertEquals("ACCEPTED", index.getJob(job).status());
                Files.delete(input);
                worker.start();
                assertThrows(IllegalStateException.class, worker::start);
                for (int i=0; i<300 && !index.getJob(job).active(); i++) Thread.sleep(200);
                assertTrue(index.getJob(job).active());
                assertTrue(index.search("docs","valve",1).getFirst().content().contains("001.50"));
                index.delete("docs","valve","del");
                assertTrue(index.search("docs","valve",1).isEmpty());
            }
            assertFalse(transport.isTerminated());
            assertTrue(pool.getCompletedTaskCount() >= 2, "Preparation and publication must run on the host pool");
            assertEquals("alive", pool.submit(() -> "alive").get(5, TimeUnit.SECONDS));
            try (var connection = db.getConnection()) { assertTrue(connection.isValid(5)); }
        }
    }
}
