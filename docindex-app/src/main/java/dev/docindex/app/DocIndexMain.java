package dev.docindex.app;

import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.core.parser.ForkedTextParser;
import dev.docindex.core.parser.MarkdownIrParser;
import dev.docindex.core.parser.ParserProcessRunner;
import dev.docindex.core.parser.LocalDocumentProcessor;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import org.flywaydb.core.api.FlywayException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Standalone entry point for local parsing and processing. */
public final class DocIndexMain {
    private static final String USAGE = """
            Usage: docindex (parse|process) FILE --out DIRECTORY
                   docindex (clean|chunk) FILE.md --out DIRECTORY
                   docindex doctor
                   docindex migrate
                   docindex collection create NAME
                   docindex ingest FILE --collection NAME --source-key KEY [--idempotency-key KEY] [--wait SECONDS]
                   docindex serve [--port PORT] [--worker]
                   docindex scan DIR --collection NAME [--prune-missing]
                   docindex gc --collection NAME --older-than-days N [--apply]
                   docindex backup --out DIR
                   docindex restore --from DIR
                   docindex worker
                   docindex source delete KEY --collection NAME --idempotency-key KEY
                   docindex job cancel ID
                   docindex job retry ID [--idempotency-key KEY]
                   docindex job get ID
                   docindex review approve ID --report-hash HASH [--actor NAME] [--idempotency-key KEY]
                   docindex review reject ID --report-hash HASH --reason TEXT [--actor NAME] [--idempotency-key KEY]
                   docindex review get ID
                   docindex search --collection NAME --query TEXT [--limit N]""";
    private static final String XBERG_WORKER_MAIN = "dev.docindex.app.XbergWorkerMain";
    static final long MAX_INPUT_BYTES = 50L * 1024 * 1024;

    private DocIndexMain() {
    }

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.println(USAGE);
            return;
        }
        try {
            if (args.length == 1 && args[0].equals("doctor")) {
                if (!IndexCommands.doctor()) {
                    System.exit(1);
                }
            } else if (args.length == 1 && args[0].equals("migrate")) {
                System.out.println("Migrations applied: " + IndexDatabase.migrate());
            } else if (args.length == 3 && args[0].equals("collection") && args[1].equals("create")) {
                System.out.println(IndexCommands.createCollection(args[2]));
            } else if (args.length >= 6 && args[0].equals("ingest")
                    && args[2].equals("--collection") && args[4].equals("--source-key")) {
                int end = args.length;
                int wait = 0;
                if (end >= 8 && args[end - 2].equals("--wait")) {
                    wait = Integer.parseInt(args[end - 1]);
                    if (wait < 1 || wait > 86400) throw new IllegalArgumentException("Wait must be 1..86400 seconds");
                    end -= 2;
                }
                if (end != 6 && !(end == 8 && args[6].equals("--idempotency-key"))) throw new IllegalArgumentException(USAGE);
                String key = end == 6 ? UUID.randomUUID().toString() : args[7];
                System.out.println(IndexCommands.ingest(Path.of(args[1]), args[3], args[5], key, wait));
            } else if (args.length >= 1 && args[0].equals("serve")) {
                IndexCommands.serve(args);
            } else if (args.length == 7 && args[0].equals("source") && args[1].equals("delete")
                    && args[3].equals("--collection") && args[5].equals("--idempotency-key")) {
                System.out.println(IndexCommands.delete(args[2], args[4], args[6]));
            } else if (args.length == 3 && args[0].equals("job") && args[1].equals("cancel")) {
                System.out.println(IndexCommands.cancel(args[2]));
            } else if ((args.length == 3 || args.length == 5 && args[3].equals("--idempotency-key"))
                    && args[0].equals("job") && args[1].equals("retry")) {
                System.out.println(IndexCommands.retry(args[2], args.length == 5 ? args[4] : UUID.randomUUID().toString()));
            } else if (args.length == 3 && args[0].equals("job") && args[1].equals("get")) {
                System.out.println(IndexCommands.job(args[2]));
            } else if ((args.length == 4 || args.length == 5 && args[4].equals("--prune-missing"))
                    && args[0].equals("scan") && args[2].equals("--collection")) {
                System.out.println(IndexCommands.scan(Path.of(args[1]), args[3], args.length == 5));
            } else if ((args.length == 5 || args.length == 6 && args[5].equals("--apply"))
                    && args[0].equals("gc") && args[1].equals("--collection") && args[3].equals("--older-than-days")) {
                System.out.println(IndexCommands.gc(args[2], Integer.parseInt(args[4]), args.length == 6));
            } else if (args.length == 3 && (args[0].equals("backup") && args[1].equals("--out")
                    || args[0].equals("restore") && args[1].equals("--from"))) {
                System.out.println(IndexCommands.backup(Path.of(args[2]), args[0].equals("restore")));
            } else if (args.length == 1 && args[0].equals("worker")) {
                IndexCommands.worker();
            } else if (args.length >= 3 && args[0].equals("review")) {
                System.out.println(IndexCommands.review(args));
            } else if ((args.length == 5 || args.length == 7) && args[0].equals("search")
                    && args[1].equals("--collection") && args[3].equals("--query")
                    && (args.length == 5 || args[5].equals("--limit"))) {
                int limit = args.length == 5 ? 5 : Integer.parseInt(args[6]);
                System.out.println(IndexCommands.search(args[2], args[4], limit));
            } else {
                System.out.println(execute(args));
            }
        } catch (IOException | IllegalArgumentException | FlywayException failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
        } catch (SQLException failure) {
            System.err.println("PostgreSQL operation failed (SQLSTATE " + failure.getSQLState() + ")");
            System.exit(1);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            System.err.println("Document processing interrupted");
            System.exit(130);
        }
    }

    static Path execute(String[] args) throws IOException, InterruptedException {
        if (args.length != 4 || !List.of("parse", "process", "clean", "chunk").contains(args[0])
                || !args[2].equals("--out")) {
            throw new IllegalArgumentException(USAGE);
        }

        Path input = Path.of(args[1]);
        Path output = Path.of(args[3]).toAbsolutePath().normalize();
        Path work = output.resolve(".work");
        if (args[0].equals("clean") || args[0].equals("chunk")) {
            if (!args[1].toLowerCase(java.util.Locale.ROOT).matches("(?s).+[.](md|markdown|txt)")) {
                throw new IllegalArgumentException("Expected UTF-8 .md, .markdown or .txt input");
            }
            var snapshot = new LocalInputSnapshotStore(work.resolve("snapshots"), 8L * 1024 * 1024).capture(input);
            var document = new MarkdownIrParser().parse(snapshot, Files.readString(snapshot.path()));
            if (args[0].equals("clean")) return LocalDocumentProcessor.cleanMarkdown(document, output);
            int limit = IndexPipeline.configured(OcrProfile.disabled(),
                    System.getenv("DOCINDEX_CHUNK_MAX_CODE_POINTS")).maxChunkCodePoints();
            return LocalDocumentProcessor.chunkMarkdown(document, output, limit);
        }
        var processor = processor(work.resolve("snapshots"), work.resolve("attempts"), IndexPipeline.fromEnvironment());
        if (args[0].equals("parse")) {
            return processor.parse(input, output);
        }
        return processor.process(input, output, new Scope("local", "preview", UUID.randomUUID().toString(), 1));
    }

    static LocalDocumentProcessor processor(Path snapshotRoot, Path attemptRoot, IndexPipeline pipeline) {
        var snapshots = new LocalInputSnapshotStore(snapshotRoot, MAX_INPUT_BYTES);
        var parser = new ForkedTextParser(workerCommand(pipeline, false), attemptRoot, Duration.ofMinutes(2),
                64 * 1024, 16 * 1024 * 1024);
        return new LocalDocumentProcessor(snapshots, parser, pipeline.maxChunkCodePoints(), pipeline.parserProfile(), pipeline.policy());
    }

    static List<String> workerCommand(IndexPipeline pipeline, boolean probe) {
        var ocr = pipeline.ocr();
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.exists(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        String classPath = Arrays.stream(System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator)))
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString())
                .collect(Collectors.joining(File.pathSeparator));
        var command = new ArrayList<>(List.of(java.toString(), ParserProcessRunner.PRIVATE_JAVA_TMP, "-Xmx512m", "--enable-preview",
                "--enable-native-access=ALL-UNNAMED", "-cp", classPath));
        if (pipeline.excelProvider() != null) {
            command.add("-Ddocindex.xlsx.provider=" + pipeline.excelProvider());
        }
        String override = System.getProperty("xberg_ffi.library.path");
        if (override != null && !override.isBlank()) command.add("-Dxberg_ffi.library.path=" + override);
        command.add("-Ddocindex.parser.probe=" + probe);
        command.add(XBERG_WORKER_MAIN);
        if (ocr.enabled()) {
            command.addAll(List.of("--ocr", ocr.tessdata().toString(), String.join("+", ocr.languages()), ocr.digest()));
        }
        return List.copyOf(command);
    }
}
