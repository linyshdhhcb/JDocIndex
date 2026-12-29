package dev.docindex.app.jdbc;

import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.DocumentChunk;
import java.util.Map;
import dev.docindex.api.InputSnapshot;
import dev.docindex.core.parser.FrozenIndexDocument;
import dev.docindex.core.parser.FrozenIndexDocument.Prepared;
import dev.docindex.core.parser.LocalDocumentProcessor;
import dev.docindex.core.parser.ForkedTextParser;
import dev.docindex.core.parser.ParserProcessRunner;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.ServiceLoader;
import java.util.regex.Pattern;
import java.util.LinkedHashSet;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;

/** Shared native execution, ownership polling and review evidence checks for both worker backends. */
public final class JobArtifacts {
    private JobArtifacts() {}
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    public static String provenance(DocumentChunk chunk, Prepared prepared, String inputHash, Integer actualTokens,
                             boolean cacheHit, Integer maxTokens) throws IOException {
        var counts = new java.util.LinkedHashMap<String, Object>();
        counts.put("estimatedTokens", chunk.estimatedTokens());
        counts.put("actualTokens", actualTokens);
        counts.put("cacheHit", cacheHit);
        counts.put("maxInputTokens", maxTokens);
        return JSON.writeValueAsString(Map.of(
                "tokens", counts, "qualityConclusion", prepared.conclusion(), "limitations", prepared.warnings(),
                "precision", "MARKDOWN_UTF16", "artifactRef", prepared.artifactRef(), "sourceRanges", chunk.sourceRanges(),
                "kind", chunk.kind(), "codeLanguage", java.util.Objects.toString(chunk.codeLanguage(), ""),
                "headingPath", chunk.headingPath(), "inputSha256", inputHash));
    }

    @FunctionalInterface public interface Current { boolean get() throws SQLException; }

    public static Path parse(LocalDocumentProcessor processor, InputSnapshot snapshot, Path artifactRoot, Scope scope,
                      Integer maxTokens, Current current) throws IOException, InterruptedException, SQLException {
        try (var timer = dev.docindex.core.parser.StageTimer.PARSE.start()) {
            return leased(() -> processor.processSnapshot(snapshot, artifactRoot, scope, maxTokens), current);
        }
    }

    static <T> T leased(java.util.concurrent.Callable<T> work, Current current)
            throws IOException, InterruptedException, SQLException {
        // Interrupting this task also stops the supervised native child and its descendants.
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var parse = executor.submit(work);
            try {
                while (true) {
                    try {
                        return parse.get(1, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (java.util.concurrent.TimeoutException pending) {
                        if (!current.get()) return null;
                    }
                }
            } catch (java.util.concurrent.ExecutionException failure) {
                if (failure.getCause() instanceof IOException io) throw io;
                if (failure.getCause() instanceof InterruptedException stop) throw stop;
                if (failure.getCause() instanceof RuntimeException problem) throw problem;
                if (failure.getCause() instanceof Error error) throw error;
                throw new IOException("Leased operation failed", failure.getCause());
            } finally {
                parse.cancel(true);
            }
        }
    }

    public static Prepared approved(LocalDocumentProcessor processor, Path artifactRoot, Scope scope,
                             String inputHash, String ref, String manifest, String quality, int count) throws IOException {
        var artifact = FrozenIndexDocument.read(artifactRoot, ref, scope, inputHash);
        if (!artifact.reviewable() || processor.policy() != artifact.policy() || !manifest.equals(artifact.manifestHash())
                || !quality.equals(artifact.qualityHash())
                || count != artifact.chunks().size()) {
            throw new IOException("Frozen artifacts changed after review");
        }
        return artifact;
    }

    static int bounded(String name, int fallback, int low, int high) {
        String setting = System.getenv(name);
        if (setting == null) return fallback;
        try {
            int value = Integer.parseInt(setting);
            if (value >= low && value <= high) return value;
        } catch (NumberFormatException invalid) {
            // Report the supported range for all invalid values.
        }
        throw new IllegalArgumentException(name + " must be " + low + ".." + high);
    }

    public static LocalDocumentProcessor processor(Path snapshotRoot, Path attemptRoot, IndexPipeline pipeline) {
        var snapshots = new LocalInputSnapshotStore(snapshotRoot, maxInputBytes());
        var worker = workerCommand(pipeline, false);
        var standard = pipeline.pdfLayout() ? workerCommand(IndexPipeline.DEFAULT, false) : worker;
        var parser = new ForkedTextParser(standard, attemptRoot,
                Duration.ofSeconds(bounded("DOCINDEX_PARSER_TIMEOUT_SECONDS", 120, 1, pipeline.dualOcr() ? 600 : 240)),
                64 * 1024, 16 * 1024 * 1024, pipeline.directUtf8(), worker);
        return new LocalDocumentProcessor(snapshots, parser, pipeline.maxChunkCodePoints(), pipeline.parserProfile(), pipeline.policy(),
                pipeline.xlsxHeaderRows(), new dev.docindex.core.clean.DocumentCleaner(IndexPipeline.exclusions()));
    }

    public static List<String> workerCommand(IndexPipeline pipeline, boolean probe) {
        if (pipeline.external() != null) return pipeline.external().command(probe);
        var ocr = pipeline.ocr();
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.exists(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        // The parser JVM uses an isolated class path even when its host runs on the module path.
        var paths = new LinkedHashSet<String>();
        if (JobArtifacts.class.getModule().isNamed()) {
            ModuleLayer.boot().configuration().modules().stream()
                    .flatMap(module -> module.reference().location().stream())
                    .filter(uri -> "file".equals(uri.getScheme()))
                    .map(uri -> Path.of(uri).toString()).forEach(paths::add);
        }
        Arrays.stream(System.getProperty("java.class.path", "").split(Pattern.quote(File.pathSeparator)))
                .filter(entry -> !entry.isBlank())
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString())
                .forEach(paths::add);
        String classPath = String.join(File.pathSeparator, paths);
        var command = new ArrayList<>(List.of(java.toString(), ParserProcessRunner.PRIVATE_JAVA_TMP,
                "-Xmx" + bounded("DOCINDEX_PARSER_HEAP_MIB", 512, 128, 4096) + "m",
                "--enable-native-access=ALL-UNNAMED", "-cp", classPath));
        if (pipeline.excelProvider() != null) {
            command.add("-Ddocindex.xlsx.provider=" + pipeline.excelProvider());
        }
        String cache = System.getenv("DOCINDEX_PDF_CACHE_DIR");
        if (!probe && ocr.enabled() && cache != null && !cache.isBlank()) {
            command.add("-Ddocindex.pdf.cache=" + Path.of(cache).toAbsolutePath().normalize());
            command.add("-Ddocindex.pdf.profile=" + pipeline.parserProfile());
        }
        String override = System.getProperty("xberg_ffi.library.path");
        if (override != null && !override.isBlank()) command.add("-Dxberg_ffi.library.path=" + override);
        command.add("-Ddocindex.parser.probe=" + probe);
        String main = "dev.docindex.app.XbergWorkerMain";
        List<String> entry = List.of();
        for (var launcher : ServiceLoader.load(ParserWorkerLauncher.class, JobArtifacts.class.getClassLoader())) {
            var candidate = launcher.launch(main);
            if (candidate.isEmpty()) continue;
            if (!entry.isEmpty()) throw new IllegalStateException("Multiple parser worker launchers");
            entry = List.copyOf(candidate);
        }
        command.addAll(entry.isEmpty() ? List.of(main) : entry);
        if (ocr.enabled()) {
            command.addAll(List.of("--ocr", ocr.tessdata().toString(), String.join("+", ocr.languages()), ocr.digest()));
        }
        return List.copyOf(command);
    }

    /** Deployment admission limit. Never accept the limit from request metadata. */
    public static long maxInputBytes() {
        return inputLimit(System.getenv("DOCINDEX_MAX_INPUT_BYTES"));
    }

    public static long inputLimit(String configured) {
        if (configured == null) return 50L * 1024 * 1024;
        try {
            long limit = Long.parseLong(configured);
            if (limit >= 1 && limit <= Integer.MAX_VALUE) return limit;
        } catch (NumberFormatException invalid) {
            // Report the same range for malformed values and overflow.
        }
        throw new IllegalArgumentException("DOCINDEX_MAX_INPUT_BYTES must be 1..2147483647");
    }

    public static dev.docindex.api.InputSnapshot capture(Path root, String name, dev.docindex.task.TaskStore.Source source) throws IOException {
        try (var stream = source.open()) {
            return new LocalInputSnapshotStore(root, maxInputBytes()).capture(stream, name);
        }
    }
}
