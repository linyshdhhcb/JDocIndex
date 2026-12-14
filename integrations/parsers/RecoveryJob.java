import dev.docindex.app.JDocIndex;
import dev.docindex.app.jdbc.IndexPipeline;
import dev.docindex.rag.EmbeddingModel;
import org.h2.jdbcx.JdbcDataSource;
import java.net.URI;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;

public class RecoveryJob {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        javax.sql.DataSource db;
        if ("true".equals(System.getenv("JDI_PDF_POSTGRES"))) {
            var driver = Class.forName("org.postgresql.ds.PGSimpleDataSource");
            db = (javax.sql.DataSource) driver.getConstructor().newInstance();
            for (String option : List.of("Url", "User", "Password")) {
                var key = "DOCINDEX_TEST_JDBC_" + option.toUpperCase(java.util.Locale.ROOT);
                driver.getMethod("set" + option, String.class).invoke(db,
                        java.util.Objects.requireNonNull(System.getenv(key)));
            }
        } else {
            var local = new JdbcDataSource();
            local.setURL("jdbc:h2:file:" + root.resolve("store"));
            db = local;
        }
        var parser = IndexPipeline.fromEnvironment();
        if (!parser.ocr().enabled() && (parser.external() == null || !parser.external().backend().equals("pdf-recover")))
            throw new IllegalArgumentException("Configure Xberg OCR or select pdf-recover");
        var options = new JDocIndex.Options(256, parser.policy(), parser.ocr().tessdata(), "eng", false, parser.external());
        var config = new JDocIndex.Config("test-" + java.util.UUID.randomUUID(), root, URI.create("http://localhost"), "local", options);
        var model = EmbeddingModel.characterNgrams(128);
        JDocIndex.migrate(db);
        try (var index = JDocIndex.openWithModel(config, db, model);
             var worker = JDocIndex.workerWithModel(config, db, model)) {
            index.createCollection("docs");
            var job = index.submit("docs", "sample", "once", root.resolve("sample.pdf")).jobId();
            worker.start();
            long deadline = System.nanoTime() + Duration.ofSeconds(300).toNanos();
            while (System.nanoTime() < deadline) {
                var state = index.getJob(job);
                if (args.length > 1 && args[1].equals("--blank")) {
                    if (state.active() || "REVIEW_REQUIRED".equals(state.status()))
                        throw new AssertionError("unresolved page passed quality gate");
                    if ("FAILED".equals(state.status()) && List.of("REJECTED", "DOCUMENT_QUALITY_FAILED").contains(state.errorCode())) {
                        try (var files = Files.walk(root)) {
                            var report = files.filter(p -> p.endsWith("quality-report.json")).findFirst().orElseThrow();
                            if (!Files.readString(report).contains("Page 2 OCR unresolved"))
                                throw new AssertionError("missing failure evidence");
                        }
                        System.out.println("PASS: unresolved page rejected");
                        return;
                    }
                }
                if ("REVIEW_REQUIRED".equals(state.status())) {
                    try (var files = Files.walk(root)) {
                        var report = files.filter(p -> p.endsWith("quality-report.json")).findFirst().orElseThrow();
                        String quality = Files.readString(report);
                        if (parser.external() == null) {
                            var parsed = Files.readString(report.resolveSibling("parsed.json"));
                            if (!parsed.contains("ocr-page-2") || !parsed.contains("xberg-1.5.4"))
                                throw new AssertionError("missing recovered structure");
                        }
                        String text = Files.readString(report.resolveSibling("document.md"));
                        if (!quality.contains("Page 2 OCR recovered") || quality.contains("Page 1 OCR")
                                || quality.contains("Page 3 OCR") || !text.contains("001.50 bar")
                                || !text.contains("8427") || !text.contains("Final section"))
                            throw new AssertionError("unexpected page recovery");
                    }
                    index.review(job, state.qualityReportSha256(), "test", "approval", true, "verified fixture");
                } else if (state.active()) {
                    var hits = index.search("docs", "8427", 10);
                    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                    boolean matched = false;
                    for (var hit : hits) {
                        if (!hit.content().contains("8427")) continue;
                        var evidence = mapper.readTree(hit.provenanceJson());
                        for (var range : evidence.required("sourceRanges"))
                            if (range.path("pdfPage").asInt() == 2) matched = true;
                    }
                    if (!matched) throw new AssertionError("missing source evidence");
                    System.out.println("PASS: submit, selective OCR, review, publish, search with page 2");
                    return;
                } else if (List.of("FAILED", "REJECTED").contains(state.status()))
                    throw new AssertionError(state.status() + " " + state.errorCode());
                Thread.sleep(250);
            }
            throw new AssertionError("worker timeout");
        }
    }
}
