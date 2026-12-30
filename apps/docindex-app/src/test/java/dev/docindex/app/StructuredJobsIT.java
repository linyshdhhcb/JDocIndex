package dev.docindex.app;

import dev.docindex.app.jdbc.IndexPipeline;
import dev.docindex.app.jdbc.JdbcCatalog;
import dev.docindex.app.jdbc.JobEmbeddings;
import dev.docindex.cli.IndexCommands;
import dev.docindex.rag.EmbeddingModel;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StructuredJobsIT {
    @Test void optInOnlyInAnIsolatedWorker(@TempDir Path root) throws Exception {
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                StructuredJobsIT.class.getName(), root.toString(), IndexPipeline.DEFAULT.version());
        command.environment().keySet().removeIf(name -> name.startsWith("DOCINDEX_") || name.startsWith("RAG_"));
        command.environment().put("DOCINDEX_EVIDENCE_PROFILE", "structured-v1");
        command.environment().put("DOCINDEX_EMBEDDING_PROVIDER", "local");
        var process = command.redirectErrorStream(true).redirectOutput(root.resolve("worker.log").toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    public static void main(String[] args) throws Exception {
        assertNotEquals(args[1], IndexPipeline.DEFAULT.version());
        assertTrue(IndexPipeline.DEFAULT.parserProfile().endsWith("-text-structured-v1"));
        var root = Path.of(args[0]);
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:file:" + root.resolve("index"));
        JDocIndex.migrateJobs(db);
        var base = EmbeddingModel.characterNgrams(128);
        var options = JDocIndex.Options.defaults();
        var attempts = new AtomicInteger();
        var counter = new EmbeddingModel(base.identity(), 128, 16, input -> {
            attempts.incrementAndGet();
            return base.embed(input);
        });
        try (var client = HttpClient.newHttpClient()) {
            var remote = Map.of("DOCINDEX_EVIDENCE_PROFILE", "structured-v1", "DOCINDEX_EMBEDDING_PROVIDER", "openai");
            assertThrows(IllegalArgumentException.class, () -> IndexCommands.binding(client, remote));
            var local = IndexCommands.binding(client, System.getenv());
            assertEquals("local", local.provider());
            var settings = new JDocIndex.Config("lab", root, java.net.URI.create("http://localhost"),
                    "char-bigram-v1", options);
            var actual = new JdbcCatalog(db, settings, local).create("fresh");
            var noProbe = new EmbeddingModel(settings.model(), 512, 1, _ -> fail("must reopen offline"));
            var offline = JobEmbeddings.fixed("local", settings.model(), noProbe);
            assertEquals(actual, new JdbcCatalog(db, settings, offline).reopen("fresh"));
            assertThrows(IllegalArgumentException.class, () -> new JdbcCatalog(db, settings,
                    JobEmbeddings.fixed("local", settings.model(), base)).reopen("fresh"));
            assertThrows(IllegalArgumentException.class, () -> new JdbcCatalog(db, settings,
                    JobEmbeddings.fixed("openai", settings.model(), noProbe)).reopen("fresh"));
            var changed = new EmbeddingModel("other", 512, 1, noProbe.encoder());
            assertThrows(IllegalArgumentException.class, () -> new JdbcCatalog(db, settings,
                    JobEmbeddings.fixed("local", settings.model(), changed)).reopen("fresh"));
        }
        var unapproved = new EmbeddingModel("remote", 128, 16, counter.encoder());
        assertThrows(IllegalArgumentException.class, () -> JDocIndex.jobs(db, root, "lab", "docs", options, unapproved));
        var config = new JDocIndex.Config("lab", root, java.net.URI.create("http://localhost"), "remote", options);
        var remote = JobEmbeddings.fixed("openai", "remote", unapproved);
        assertThrows(IllegalArgumentException.class, () -> new JdbcCatalog(db, config, remote));
        assertEquals(0, attempts.get());
        var jobs = JDocIndex.jobs(db, root, "lab", "docs", options, counter);
        Path file = Files.writeString(root.resolve("doc.txt"), "先登记堵点位置。\n雨后床边通道积水时暂停巡床。");
        var id = jobs.submit("s1", "r1", file);
        assertTrue(jobs.runNext());
        var first = jobs.status(id);
        assertEquals("REVIEW_REQUIRED", first.state());
        assertEquals(2, first.total());
        assertEquals(0, attempts.get());
        assertFalse(jobs.review(id, "wrong", "expert", true));
        assertTrue(jobs.review(id, first.qualityHash(), "expert", true));
        assertTrue(jobs.runNext());
        assertEquals("PUBLISHED", jobs.status(id).state());
        assertEquals(2, jobs.search("巡床", 5).size());
        var changed = Files.writeString(file, "替换后的句子。");
        var next = jobs.submit("s1", "r2", changed);
        assertTrue(jobs.runNext());
        var pending = jobs.status(next);
        assertTrue(jobs.review(next, pending.qualityHash(), "expert", true));
        var report = root.resolve("artifacts").resolve(pending.artifact()).resolve("quality-report.json");
        Files.writeString(report, Files.readString(report) + "\n");
        var before = attempts.get();
        assertThrows(IOException.class, jobs::runNext);
        assertEquals(before, attempts.get());
        assertEquals("FAILED", jobs.status(next).state());
        assertEquals(id, jobs.search("巡床", 1).getFirst().job());
        var invalid = jobs.submit("broken", "r3", Files.writeString(file, "| 甲 | 乙 |\n| --- | --- |\n| 1 |"));
        assertTrue(jobs.runNext());
        assertEquals("REJECTED", jobs.status(invalid).state());
        assertFalse(jobs.review(invalid, jobs.status(invalid).qualityHash(), "expert", true));
    }
}
