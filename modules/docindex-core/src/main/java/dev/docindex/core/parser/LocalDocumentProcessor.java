package dev.docindex.core.parser;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocxPageHint;
import dev.docindex.api.DocumentChunk;
import dev.docindex.api.EmbeddingText;
import dev.docindex.api.ReviewPolicy;
import dev.docindex.api.DocumentStructure;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParsedDocument;
import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.ParserDiagnostics.Impact;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.api.XlsxSheet;
import dev.docindex.core.chunk.HeadingChunker;
import dev.docindex.core.clean.DocumentCleaner;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Offline processing entry point. It publishes local artifacts for review. */
public final class LocalDocumentProcessor {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> ARTIFACT_NAMES = List.of(
            ChunkManifest.NAME, "parser-result.json", "assets.json", "parsed.json", "cleaned.json", "document.md", "chunks.jsonl", "quality-report.json");
    static final String PDF_PAGES_UNMAPPED = "PDF_MARKDOWN_PAGE_RANGES_INCOMPLETE";
    static final String PARSER_WARNING = "PARSER_REPORTED_WARNINGS";

    private final LocalInputSnapshotStore snapshots;
    private final ForkedTextParser parser;
    private final MarkdownIrParser irParser = new MarkdownIrParser();
    private final int maxChunkCodePoints;
    private final String parserProfile;
    private final ReviewPolicy policy;
    private final int xlsxHeaderRows;
    private final DocumentCleaner cleaner;

    public LocalDocumentProcessor(LocalInputSnapshotStore snapshots, ForkedTextParser parser, int maxChunkCodePoints) {
        this(snapshots, parser, maxChunkCodePoints, "custom-worker-v" + ParserFiles.VERSION);
    }

    public LocalDocumentProcessor(LocalInputSnapshotStore snapshots, ForkedTextParser parser,
                                  int maxChunkCodePoints, String parserProfile) {
        this(snapshots, parser, maxChunkCodePoints, parserProfile, ReviewPolicy.MANUAL);
    }

    public LocalDocumentProcessor(LocalInputSnapshotStore snapshots, ForkedTextParser parser,
                                  int maxChunkCodePoints, String parserProfile, ReviewPolicy policy) {
        this(snapshots, parser, maxChunkCodePoints, parserProfile, policy, 1);
    }

    public LocalDocumentProcessor(LocalInputSnapshotStore snapshots, ForkedTextParser parser,
                                  int maxChunkCodePoints, String parserProfile, ReviewPolicy policy, int xlsxHeaderRows) {
        this(snapshots, parser, maxChunkCodePoints, parserProfile, policy, xlsxHeaderRows, new DocumentCleaner());
    }

    public LocalDocumentProcessor(LocalInputSnapshotStore snapshots, ForkedTextParser parser,
                                  int maxChunkCodePoints, String parserProfile, ReviewPolicy policy,
                                  int xlsxHeaderRows, DocumentCleaner cleaner) {
        this.cleaner = Objects.requireNonNull(cleaner);
        this.xlsxHeaderRows = xlsxHeaderRows;
        this.policy = Objects.requireNonNull(policy);
        this.parserProfile = Objects.requireNonNull(parserProfile);
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.parser = Objects.requireNonNull(parser, "parser");
        if (maxChunkCodePoints < 1) {
            throw new IllegalArgumentException("Chunk size must be positive");
        }
        this.maxChunkCodePoints = maxChunkCodePoints;
    }

    public ReviewPolicy policy() {
        return policy;
    }

    /** Export one Markdown stage without constructing a native parser or re-running cleanup. */
    public static Path cleanMarkdown(ParsedDocument document, Path root) throws IOException {
        var result = new DocumentCleaner().clean(document);
        return publishStage(root, "cleaned.json", file -> writeJson(file, result));
    }

    public static Path chunkMarkdown(ParsedDocument document, Path root, int limit) throws IOException {
        var scope = new Scope("local", "markdown-" + limit, document.input().sha256(), 1);
        var result = new HeadingChunker(limit).chunkRaw(document, scope);
        return publishStage(root, "chunks.jsonl", file -> writeChunks(file, result));
    }

    @FunctionalInterface
    private interface StageWriter {
        void write(Path file) throws IOException;
    }

    private static Path publishStage(Path root, String name, StageWriter writer) throws IOException {
        Path folder = Files.createDirectories(root.toAbsolutePath().normalize());
        Path staged = Files.createTempDirectory(folder, ".stage-");
        try {
            writer.write(staged.resolve(name));
            return Files.move(staged, folder.resolve("document-" + UUID.randomUUID()), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(staged.resolve(name));
            Files.deleteIfExists(staged);
            throw failure;
        }
    }

    public Path parse(Path source, Path outputRoot) throws IOException, InterruptedException {
        return export(snapshots.capture(source), outputRoot, null, null);
    }

    public Path process(Path source, Path outputRoot, Scope scope) throws IOException, InterruptedException {
        Objects.requireNonNull(scope, "scope");
        return processSnapshot(snapshots.capture(source), outputRoot, scope);
    }

    public Path processSnapshot(InputSnapshot snapshot, Path outputRoot, Scope scope)
            throws IOException, InterruptedException {
        return processSnapshot(snapshot, outputRoot, scope, null);
    }

    public Path processSnapshot(InputSnapshot snapshot, Path outputRoot, Scope scope, Integer maxInputTokens)
            throws IOException, InterruptedException {
        return export(snapshot, outputRoot, Objects.requireNonNull(scope, "scope"), maxInputTokens);
    }

    private Path export(InputSnapshot snapshot, Path outputRoot, Scope scope, Integer maxInputTokens)
            throws IOException, InterruptedException {
        int targetTokens = maxInputTokens == null ? HeadingChunker.TARGET : Math.min(maxInputTokens, HeadingChunker.TARGET);
        var budget = new TokenBudget(targetTokens, Math.min(HeadingChunker.OVERLAP, targetTokens / 2), maxInputTokens,
                EmbeddingText.ESTIMATOR, EmbeddingText.DOCUMENT, EmbeddingText.QUERY);
        var chunker = new HeadingChunker(maxChunkCodePoints, targetTokens, budget.overlapTokens(), xlsxHeaderRows);
        String profile = StructuredText.profile(parserProfile, snapshot);
        boolean structured = profile.endsWith(StructuredText.SUFFIX);
        if (structured && policy != ReviewPolicy.MANUAL) throw new IOException("Structured text requires manual review");
        var extraction = parser.extract(snapshot, structured);
        var parsed = irParser.parse(snapshot, extraction.markdown(), extraction.pdfPageCoverage(),
                extraction.diagnostics(), extraction.docxPageHints(), extraction.pptxSlideCoverage(),
                extraction.xlsxSheets(), extraction.structure());
        var splitter = structured ? new StructuredText(maxChunkCodePoints, targetTokens) : null;
        if (splitter != null) parsed = splitter.split(parsed, extraction.markdown());
        var document = parsed.withIdentity(scope, profile, fingerprint(snapshot.sha256(), profile));
        var cleaned = scope == null ? null : cleaner.clean(document);
        List<DocumentChunk> chunks;
        String budgetFailure = null;
        try (var timer = StageTimer.CHUNK.start()) {
            boolean blocked = splitter != null && splitter.blocked();
            chunks = scope == null || blocked ? List.of() : chunker.chunk(document, scope, cleaned);
        } catch (HeadingChunker.BudgetExceeded failure) {
            chunks = List.of();
            budgetFailure = failure.getMessage();
        }

        Path root = Files.createDirectories(outputRoot.toAbsolutePath().normalize());
        Path staged = Files.createTempDirectory(root, ".export-");
        Path published = root.resolve("document-" + UUID.randomUUID());
        var resources = document.structure() == null ? null : document.structure().resources();
        try {
            if (resources != null) {
                for (var ref : resources.files()) {
                    Path source = extraction.artifact().resolveSibling(ref.name());
                    ForkedTextParser.verifySnapshot(source, ref.bytes(), ref.sha256());
                    Path target = staged.resolve(ref.name());
                    Files.copy(source, target, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    ForkedTextParser.verifySnapshot(target, ref.bytes(), ref.sha256());
                }
                ParserFiles.write(staged.resolve("assets.json"), 1024 * 1024, resources);
            }
            Files.copy(extraction.artifact(), staged.resolve("parser-result.json"));
            Files.writeString(staged.resolve("document.md"), extraction.markdown(), StandardOpenOption.CREATE_NEW);
            var evidence = splitter == null ? null : splitter.evidence(ChunkManifest.hashFile(staged.resolve("document.md")));
            String parsedHash = writeJson(staged.resolve("parsed.json"), document);
            String cleanedHash = cleaned == null ? null : writeJson(staged.resolve("cleaned.json"), cleaned);
            String chunksSha = scope == null ? null : writeChunks(staged.resolve("chunks.jsonl"), chunks);
            writeJson(staged.resolve("quality-report.json"), report(document, scope, chunks, chunksSha,
                    parsedHash, cleaned, cleanedHash, budget, budgetFailure, evidence));
            if (scope != null) {
                ChunkManifest.write(staged, document, chunks);
            }
            return publish(() -> Files.move(staged, published, StandardCopyOption.ATOMIC_MOVE));
        } catch (IOException | RuntimeException failure) {
            try {
                if (resources != null) {
                    for (var ref : resources.files()) {
                        Files.deleteIfExists(staged.resolve(ref.name()));
                    }
                }
                for (String name : ARTIFACT_NAMES) {
                    Files.deleteIfExists(staged.resolve(name));
                }
                Files.delete(staged);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    @FunctionalInterface
    interface AtomicPublication {
        Path move() throws IOException;
    }

    // Windows readers may briefly hold a staged file without FILE_SHARE_DELETE.
    static Path publish(AtomicPublication operation) throws IOException {
        for (int delay = 20; ; delay *= 2) {
            try {
                return operation.move();
            } catch (java.nio.file.AccessDeniedException denied) {
                if (delay > 320) throw denied;
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    denied.addSuppressed(interrupted);
                    throw denied;
                }
            }
        }
    }

    private QualityReport report(ParsedDocument document, Scope scope, List<DocumentChunk> chunks, String chunksSha, String parsedHash,
                                 DocumentCleaner.Result cleaned, String cleanedHash, TokenBudget budget, String budgetFailure,
                                 StructuredText.Evidence evidence) {
        var warnings = new ArrayList<String>();
        if (evidence != null) {
            evidence.issues().stream().map(StructuredText.Issue::code).distinct().forEach(warnings::add);
        }
        if (budgetFailure != null) {
            warnings.add(budgetFailure);
        }
        if (cleaned != null && cleaned.blocks().stream().flatMap(e -> e.changes().stream())
                .anyMatch(change -> "EXCLUDE".equals(change.action()))) {
            warnings.add("REVIEW_PDF_EXCLUSIONS");
        }
        if (cleaned != null && cleaned.flagged("REPLACEMENT_CHARACTER")) {
            warnings.add("TEXT_ENCODING_REVIEW");
        }
        var tree = document.structure();
        if (tree != null && tree.attachmentCount() > 0) {
            warnings.add("ATTACHMENTS_NOT_INDEXED");
        }
        if (tree != null && tree.wordSource() != null) {
            warnings.addAll(tree.wordSource().reviewReasons());
        }
        var coverage = document.pdfPageCoverage();
        var slides = document.pptxSlideCoverage();
        var sheets = document.xlsxSheets();
        if (!sheets.isEmpty()) {
            if (sheets.stream().map(XlsxSheet::evidence).filter(Objects::nonNull)
                    .flatMap(e -> e.cells().stream())
                    .anyMatch(cell -> cell.formula() != null && !"VERIFIED".equals(cell.calculationStatus()))) {
                warnings.add("XLSX_FORMULA_UNVERIFIED");
            }
            if (document.blocks().stream().anyMatch(block -> block.xlsxSheet() == null)) {
                warnings.add("XLSX_SHEET_RANGES_INCOMPLETE");
            } else if (scope != null) {
                var indexedSheets = chunks.stream().flatMap(chunk -> chunk.sourceRanges().stream())
                        .map(DocumentChunk.SourceRange::xlsxSheet).collect(java.util.stream.Collectors.toSet());
                if (sheets.stream().anyMatch(sheet -> !sheet.empty() && !indexedSheets.contains(sheet.source()))) {
                    warnings.add("XLSX_SHEET_WITHOUT_INDEXED_TEXT");
                }
            }
        } else if (slides != null) {
            if (!slides.sourceOrderVerified()) {
                warnings.add("PPTX_SOURCE_ORDER_UNVERIFIED");
            } else if (!slides.bodyCoverageComplete()
                    || document.blocks().stream().anyMatch(block -> block.pptxSlide() == null)) {
                warnings.add("PPTX_SLIDE_COVERAGE_INCOMPLETE");
            } else if (scope != null && chunks.stream().flatMap(chunk -> chunk.sourceRanges().stream())
                    .map(DocumentChunk.SourceRange::pptxSlide).distinct().count()
                    < slides.slides().stream().filter(slide -> !slide.emptyBodyConfirmed()).count()) {
                warnings.add("PPTX_SLIDE_WITHOUT_INDEXED_TEXT");
            }
        } else if (coverage == null) {
            warnings.add("ORIGINAL_PAGE_COVERAGE_UNKNOWN");
        } else {
            if (coverage.expectedPages() == 0 || coverage.pages().size() != coverage.expectedPages()
                    || coverage.pages().stream().anyMatch(page -> page.state() != PdfPageCoverage.State.PROCESSED_NONEMPTY
                    && page.state() != PdfPageCoverage.State.PROCESSED_EMPTY_CONFIRMED)) {
                warnings.add("PDF_PAGE_COVERAGE_INCOMPLETE");
            }
            if (document.blocks().stream().anyMatch(block -> block.pdfPage() == null)) {
                warnings.add(PDF_PAGES_UNMAPPED);
            }
        }
        var otherBlocks = document.blocks().stream().filter(block -> block.kind() == ParsedDocument.Kind.OTHER)
                .map(ParsedDocument.Block::ordinal).toList();
        if (!otherBlocks.isEmpty()) {
            warnings.add("NON_PARAGRAPH_BLOCKS_REQUIRE_REVIEW");
        }
        if (scope != null && chunks.isEmpty()) {
            warnings.add("NO_INDEXABLE_PARAGRAPHS");
        }
        if (chunks.stream().anyMatch(c -> c.embeddingInput().codePointCount(0, c.embeddingInput().length()) > maxChunkCodePoints
                || c.estimatedTokens() > budget.targetTokens())) {
            warnings.add("UNSPLITTABLE_CONTENT_OVER_BUDGET");
        }
        var diagnostics = document.diagnostics();
        if (diagnostics.warnings().stream().anyMatch(warning -> warning.impact() == Impact.REVIEW)) {
            warnings.add(PARSER_WARNING);
        }
        if (diagnostics.warnings().stream().anyMatch(warning -> warning.impact() == Impact.INCOMPLETE_CONTENT)) {
            warnings.add("PARSER_CONTENT_INCOMPLETE");
        }
        if (diagnostics.warnings().stream().anyMatch(warning -> warning.impact() == Impact.TRUNCATED_CONTENT)) {
            warnings.add("PARSER_CONTENT_TRUNCATED");
        }
        if (diagnostics.ocrFailureCount() > 0) {
            warnings.add("PARSER_OCR_FAILURES");
        }
        if (diagnostics.warningCount() > diagnostics.warnings().size()
                || diagnostics.ocrFailureCount() > diagnostics.ocrFailures().size()) {
            warnings.add("PARSER_DIAGNOSTICS_INCOMPLETE");
        }
        var manifest = scope == null ? null : new ChunkSummary(scope, maxChunkCodePoints, chunks.size(), chunksSha, budget);
        var effective = scope == null ? ReviewPolicy.MANUAL : policy;
        return new QualityReport(QualityGate.VERSION, effective, QualityGate.conclusion(effective, warnings), "MARKDOWN_UTF16", document.input().sha256(),
                coverage, document.docxPageHints(), SlideSummary.from(slides),
                sheets.stream().map(SheetStatus::from).toList(), diagnostics, warnings, otherBlocks, manifest, Capabilities.from(tree),
                ParsedDocument.SCHEMA_VERSION, document.parserProfile(), document.parserFingerprint(), parsedHash,
                cleaned == null ? null : new Cleaning(cleaned.version(), cleanedHash,
                        cleaned.blocks().stream().mapToInt(b -> b.changes().size()).sum()), evidence);
    }

    static String fingerprint(String inputHash, String profile) throws IOException {
        byte[] identity = JSON.writeValueAsBytes(List.of(inputHash, profile, ParsedDocument.SCHEMA_VERSION));
        return HexFormat.of().formatHex(sha256().digest(identity));
    }

    private static String writeJson(Path file, Object value) throws IOException {
        var digest = sha256();
        try (var output = new DigestOutputStream(Files.newOutputStream(file, StandardOpenOption.CREATE_NEW), digest)) {
            JSON.writeValue(output, value);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String writeChunks(Path file, List<DocumentChunk> chunks) throws IOException {
        var digest = sha256();
        try (var output = new DigestOutputStream(Files.newOutputStream(file, StandardOpenOption.CREATE_NEW), digest)) {
            for (DocumentChunk chunk : chunks) {
                output.write(JSON.writeValueAsString(chunk).getBytes(StandardCharsets.UTF_8));
                output.write('\n');
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private record QualityReport(String gateVersion, ReviewPolicy reviewPolicy, String conclusion, String provenance, String inputSha256,
                                 PdfPageCoverage pdfPageCoverage, List<DocxPageHint> docxPageHints,
                                 SlideSummary pptxSlideCoverage, List<SheetStatus> xlsxSheets, ParserDiagnostics diagnostics, List<String> warnings,
                                 List<Integer> otherBlocks,
                                 ChunkSummary chunks, Capabilities capabilities, int schemaVersion,
                                 String parserProfile, String parserFingerprint, String parsedSha256, Cleaning cleaning,
                                 @JsonInclude(JsonInclude.Include.NON_NULL)
                                 StructuredText.Evidence evidence) {
    }

    private record Cleaning(String version, String sha256, int events) {
    }

    private record Capabilities(String parser, String mimeType, int nodes, long grids, int tableViews,
                                int formulas, int attachments, Boolean ocrUsed, Integer images) {
        static Capabilities from(DocumentStructure tree) {
            return tree == null ? null : new Capabilities(tree.parser(), tree.mimeType(), tree.nodes().size(),
                    tree.nodes().stream().filter(node -> node.grid() != null).count(), tree.tables().size(),
                    tree.formulas().size(), tree.attachmentCount(),
                    tree.metadata() == null ? null : tree.metadata().ocrUsed(),
                    tree.resources() == null ? null : tree.resources().images().size());
        }
    }

    private record SheetStatus(XlsxSheet.Reference source, boolean empty, XlsxSheet.Range body,
                               Integer verifiedTableRows, Integer verifiedTableColumns,
                               String cellProvider, Integer physicalCells, Boolean cellRangesVerified) {
        static SheetStatus from(XlsxSheet sheet) {
            var table = sheet.table();
            var evidence = sheet.evidence();
            return new SheetStatus(sheet.source(), sheet.empty(), sheet.body(),
                    table == null ? null : table.rows().size(), table == null ? null : table.columns(),
                    evidence == null ? null : evidence.provider(),
                    evidence == null ? null : evidence.cells().size(),
                    evidence == null ? null : evidence.aligned());
        }
    }

    private record SlideSummary(int expectedSlides, boolean sourceOrderVerified, List<SlideStatus> slides) {
        static SlideSummary from(PptxSlideCoverage coverage) {
            return coverage == null ? null : new SlideSummary(coverage.expectedSlides(), coverage.sourceOrderVerified(),
                    coverage.slides().stream().map(slide -> new SlideStatus(slide.number(), slide.hidden(),
                            slide.speakerNotes() != null && !slide.speakerNotes().isBlank(), slide.body(), slide.emptyBodyConfirmed())).toList());
        }
    }

    private record SlideStatus(int number, boolean hidden, boolean hasSpeakerNotes,
                               PptxSlideCoverage.Range body, boolean emptyBodyConfirmed) {
    }

    private record TokenBudget(int targetTokens, int overlapTokens, Integer maxInputTokens, String estimator,
                               String documentTemplateVersion, String queryTemplateVersion) {}

    private record ChunkSummary(Scope scope, int maxCodePoints, int count, String sha256, TokenBudget budget) {
    }
}
