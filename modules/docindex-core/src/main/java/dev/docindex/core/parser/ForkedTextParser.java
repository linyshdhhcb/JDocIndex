package dev.docindex.core.parser;

import dev.docindex.api.DocumentStructure;
import dev.docindex.api.DocxPageHint;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.api.XlsxSheet;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Executes a configured text parser worker and validates its attempt-local result. */
public final class ForkedTextParser {
    private static final int MAX_PAGES = 2000;
    private static java.util.concurrent.Semaphore sharedWorkers;
    private final java.util.concurrent.Semaphore workers;

    private static synchronized java.util.concurrent.Semaphore processSlots() {
        if (sharedWorkers == null) {
            int slots;
            try {
                slots = Integer.parseInt(System.getenv().getOrDefault("DOCINDEX_PARSER_PROCESSES", "2"));
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("DOCINDEX_PARSER_PROCESSES must be 1..64", invalid);
            }
            if (slots < 1 || slots > 64) {
                throw new IllegalArgumentException("DOCINDEX_PARSER_PROCESSES must be 1..64");
            }
            sharedWorkers = new java.util.concurrent.Semaphore(slots, true);
        }
        return sharedWorkers;
    }
    private final ParserProcessRunner runner = new ParserProcessRunner();
    private final List<String> command;
    private final List<String> pdfCommand;
    private final Path attemptRoot;
    private final Duration timeout;
    private final int maxLogBytes;
    private final int maxResultBytes;

    static void validatePages(DocumentStructure tree, PdfPageCoverage coverage) throws IOException {
        if (tree == null || !tree.parser().startsWith("external:") || coverage == null) return;
        var actual = new java.util.HashSet<Integer>();
        for (var node : tree.nodes()) {
            if (!"source-page".equals(node.type())) continue;
            var page = node.nativePage();
            if (page == null || !page.equals(node.nativePageEnd()) || !actual.add(page))
                throw new IOException("Invalid source page");
        }
        for (var page : coverage.pages()) {
            if (actual.remove(page.number()) != (page.markdownRange() != null))
                throw new IOException("Page structure and Markdown disagree");
        }
        if (!actual.isEmpty()) throw new IOException("Unknown source page");
    }
    private final boolean directUtf8;

    public ForkedTextParser(List<String> command, Path attemptRoot, Duration timeout,
                            int maxLogBytes, int maxResultBytes) {
        this(command, attemptRoot, timeout, maxLogBytes, maxResultBytes, false);
    }

    public ForkedTextParser(List<String> command, Path attemptRoot, Duration timeout,
                            int maxLogBytes, int maxResultBytes, boolean directUtf8) {
        this(command, attemptRoot, timeout, maxLogBytes, maxResultBytes, directUtf8, command);
    }

    public ForkedTextParser(List<String> command, Path attemptRoot, Duration timeout,
                            int maxLogBytes, int maxResultBytes, boolean directUtf8, List<String> pdfCommand) {
        this.directUtf8 = directUtf8;
        this.workers = processSlots();
        this.command = List.copyOf(command);
        this.pdfCommand = List.copyOf(pdfCommand);
        if (command.isEmpty() || pdfCommand.isEmpty() || maxLogBytes < 0) {
            throw new IllegalArgumentException("A parser command and nonnegative log limit are required");
        }
        this.attemptRoot = attemptRoot.toAbsolutePath().normalize();
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("Parser timeout must be positive");
        }
        this.maxLogBytes = maxLogBytes;
        this.maxResultBytes = ParserFiles.requireResultLimit(maxResultBytes);
    }

    public Extraction extract(InputSnapshot snapshot) throws IOException, InterruptedException {
        return extract(snapshot, false);
    }

    Extraction extract(InputSnapshot snapshot, boolean strictText) throws IOException, InterruptedException {
        workers.acquire();
        try {
            return extractIsolated(snapshot, strictText);
        } finally {
            workers.release();
        }
    }

    private Extraction extractIsolated(InputSnapshot snapshot, boolean strictText) throws IOException, InterruptedException {
        verifySnapshot(snapshot.path(), snapshot.sizeBytes(), snapshot.sha256());
        Path attempt = Files.createTempDirectory(Files.createDirectories(attemptRoot), "parse-");
        ParserFiles.write(attempt.resolve(ParserFiles.REQUEST), ParserFiles.REQUEST_LIMIT,
                new ParserFiles.Request(ParserFiles.VERSION, snapshot.path().toString(), snapshot.sizeBytes(),
                        snapshot.sha256(), maxResultBytes));
        String text = directUtf8 || strictText ? smallText(snapshot) : null;
        if (strictText && text == null) throw new IOException("Expected strict UTF-8 text up to 1 MiB");
        if (text != null) {
            ParserFiles.write(attempt.resolve(ParserFiles.RESULT), maxResultBytes,
                    new ParserFiles.Response(ParserFiles.VERSION, snapshot.sha256(), text, null,
                            ParserDiagnostics.EMPTY, List.of(), null, List.of()));
        } else {
            boolean pdf = snapshot.path().getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf");
            var process = runner.run(pdf ? pdfCommand : command, attempt, timeout, maxLogBytes);
            if (process.exitCode() != 0) {
                throw new ParserWorkerException(process);
            }
        }
        verifySnapshot(snapshot.path(), snapshot.sizeBytes(), snapshot.sha256());

        Path file = attempt.resolve(ParserFiles.RESULT);
        var response = ParserFiles.read(file, maxResultBytes, ParserFiles.Response.class);
        if (response.version() != ParserFiles.VERSION || !snapshot.sha256().equals(response.inputSha256())
                || response.markdown() == null || response.markdown().isBlank()) {
            throw new IOException("Parser worker returned an invalid result for the input snapshot");
        }
        var coverage = response.pdfPageCoverage();
        if (coverage != null && coverage.expectedPages() > MAX_PAGES
                || response.pptxSlideCoverage() != null && response.pptxSlideCoverage().expectedSlides() > MAX_PAGES
                || response.xlsxSheets().size() > MAX_PAGES || response.docxPageHints().size() > MAX_PAGES
                || response.docxPageHints().stream().anyMatch(hint -> hint.page() > MAX_PAGES)) {
            throw new IOException("Parser exceeded the page limit");
        }
        var tree = response.structure();
        validatePages(tree, coverage);
        if (tree != null && tree.resources() != null) {
            var nativeFile = tree.resources().nativeResult();
            Path raw = attempt.resolve(nativeFile.name());
            verifySnapshot(raw, nativeFile.bytes(), nativeFile.sha256());
            ParserFiles.validateNativeContent(raw, response.markdown());
        }
        if (coverage != null && coverage.pages().stream().anyMatch(page -> page.markdownRange() != null
                && page.markdownRange().end() > response.markdown().length())) {
            throw new IOException("PDF page range exceeds the parser Markdown output");
        }
        var hints = response.docxPageHints();
        var slides = response.pptxSlideCoverage();
        var sheets = response.xlsxSheets();
        if (coverage != null && !hints.isEmpty() || slides != null && (coverage != null || !hints.isEmpty())
                || !sheets.isEmpty() && (slides != null || coverage != null || !hints.isEmpty())) {
            throw new IOException("Parser returned conflicting source formats");
        }
        int previousPage = 0;
        int previousEnd = 0;
        for (var hint : hints) {
            if (hint.page() <= previousPage || hint.markdownStart() < previousEnd
                    || hint.markdownEnd() > response.markdown().length()) {
                throw new IOException("Invalid DOCX page hint range");
            }
            previousPage = hint.page();
            previousEnd = hint.markdownEnd();
        }
        String markdown = PdfColumnOrder.apply(response.markdown(), coverage, response.columnBreaks());
        if (slides != null) {
            try {
                var presentation = slides.inPresentationOrder(markdown);
                markdown = presentation.text();
                slides = presentation.coverage();
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid slide range in parser Markdown output", e);
            }
        }
        int sheetEnd = 0;
        var sheetNames = new HashSet<String>();
        for (int i = 0; i < sheets.size(); i++) {
            var sheet = sheets.get(i);
            var range = sheet.body();
            if (sheet.source().position() != i + 1 || !sheetNames.add(sheet.source().name())
                    || range != null && (range.start() < sheetEnd || range.end() > markdown.length())) {
                throw new IOException("Invalid workbook sheet order or Markdown range");
            }
            if (range != null) {
                sheetEnd = range.end();
            }
        }
        return new Extraction(markdown, file, coverage, response.diagnostics(), hints, slides, sheets, response.structure());
    }

    // Only strict UTF-8 text. Other encodings, binary content and native formats stay isolated.
    private static String smallText(InputSnapshot snapshot) throws IOException {
        String name = snapshot.path().getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (snapshot.sizeBytes() > 1_048_576 || !(name.endsWith(".txt") || name.endsWith(".md"))) return null;
        try (var in = Files.newInputStream(snapshot.path(), LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = in.readNBytes((int) snapshot.sizeBytes() + 1);
            if (data.length != snapshot.sizeBytes()
                    || !HexFormat.of().formatHex(sha256().digest(data)).equals(snapshot.sha256())) {
                throw new IOException("Input snapshot changed");
            }
            String text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(data)).toString();
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            if (text.isBlank() || text.chars().anyMatch(ch -> Character.isISOControl(ch)
                    && ch != '\n' && ch != '\r' && ch != '\t')) return null;
            return text;
        } catch (java.nio.charset.CharacterCodingException unsupported) {
            return null;
        }
    }

    static void verifySnapshot(Path path, long expectedSize, String expectedSha) throws IOException {
        if (!path.isAbsolute() || expectedSize < 0 || expectedSha == null || !expectedSha.matches("[0-9a-f]{64}")
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid input snapshot reference");
        }
        var digest = sha256();
        var buffer = new byte[8192];
        long remaining = expectedSize;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            while (remaining > 0) {
                int count = input.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                if (count < 0) {
                    throw new IOException("Input snapshot size changed");
                }
                remaining -= count;
                digest.update(buffer, 0, count);
            }
            if (input.read() != -1) {
                throw new IOException("Input snapshot size changed");
            }
        }
        if (!expectedSha.equals(HexFormat.of().formatHex(digest.digest()))) {
            throw new IOException("Input snapshot SHA-256 changed");
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    public record Extraction(String markdown, Path artifact, PdfPageCoverage pdfPageCoverage,
                             ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints,
                             PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets, DocumentStructure structure) {
        public Extraction(String markdown, Path artifact, PdfPageCoverage pdfPageCoverage,
                             ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints,
                             PptxSlideCoverage pptxSlideCoverage, List<XlsxSheet> xlsxSheets) {
            this(markdown, artifact, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, xlsxSheets, null);
        }

        public Extraction(String markdown, Path artifact, PdfPageCoverage pdfPageCoverage,
                ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage) {
            this(markdown, artifact, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, List.of());
        }

        public Extraction(String markdown, Path artifact, PdfPageCoverage pdfPageCoverage,
                ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints) {
            this(markdown, artifact, pdfPageCoverage, diagnostics, docxPageHints, null);
        }

        public Extraction(String markdown, Path artifact) {
            this(markdown, artifact, null);
        }

        public Extraction(String markdown, Path artifact, PdfPageCoverage pdfPageCoverage) {
            this(markdown, artifact, pdfPageCoverage, ParserDiagnostics.EMPTY);
        }

        public Extraction(String markdown, Path artifact, PdfPageCoverage pdfPageCoverage,
                          ParserDiagnostics diagnostics) {
            this(markdown, artifact, pdfPageCoverage, diagnostics, List.of());
        }
    }
}
