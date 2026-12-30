package dev.docindex.app.jdbc;

import dev.docindex.api.WorkbookEvidenceReader;
import dev.docindex.api.ReviewPolicy;
import dev.docindex.api.PdfBlankPageVerifier;

import java.io.IOException;
import java.util.ServiceLoader;
import java.util.Objects;

/** Content-affecting settings shared by local processing, ingest identity and the worker. */
public record IndexPipeline(OcrProfile ocr, int maxChunkCodePoints, String excelProvider, ReviewPolicy policy,
                            PythonParser external) {
    public IndexPipeline(OcrProfile ocr, int maxChunkCodePoints, String excelProvider, ReviewPolicy policy) {
        this(ocr, maxChunkCodePoints, excelProvider, policy, null);
    }

    public IndexPipeline(OcrProfile ocr, int maxChunkCodePoints, String excelProvider) {
        this(ocr, maxChunkCodePoints, excelProvider, ReviewPolicy.MANUAL);
    }

    public IndexPipeline(OcrProfile ocr, int maxChunkCodePoints) {
        this(ocr, maxChunkCodePoints, null);
    }

    public static final int DEFAULT_CHUNK_CODE_POINTS = 2048;
    public static final IndexPipeline DEFAULT = new IndexPipeline(OcrProfile.disabled(), DEFAULT_CHUNK_CODE_POINTS);
    private static final String BUDGET_ENV = "DOCINDEX_CHUNK_MAX_CODE_POINTS";

    public IndexPipeline {
        Objects.requireNonNull(ocr);
        Objects.requireNonNull(policy);
        if (external != null && (ocr.enabled() || excelProvider != null || policy != ReviewPolicy.MANUAL)) {
            throw new IllegalArgumentException("External parsers require MANUAL review without Xberg OCR or Excel options");
        }
        if (maxChunkCodePoints < 1) {
            throw new IllegalArgumentException(BUDGET_ENV + " must be a positive integer");
        }
    }

    public static IndexPipeline fromEnvironment() throws IOException {
        checkEnhancement(System.getenv().getOrDefault("DOCINDEX_MINERU_ENABLED", "false"));
        var pipeline = configured(OcrProfile.fromEnvironment(), System.getenv(BUDGET_ENV));
        ReviewPolicy policy;
        try {
            policy = ReviewPolicy.valueOf(System.getenv().getOrDefault("DOCINDEX_REVIEW_POLICY", "MANUAL"));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("DOCINDEX_REVIEW_POLICY must be MANUAL, VERIFIED or ALLOW_UNPAGED");
        }
        String provider = switch (System.getenv().getOrDefault("DOCINDEX_XLSX_CELLS", "false")) {
            case "false" -> null;
            case "true" -> excelReader().version();
            default -> throw new IllegalArgumentException("DOCINDEX_XLSX_CELLS must be true or false");
        };
        return new IndexPipeline(pipeline.ocr(), pipeline.maxChunkCodePoints(), provider, policy, PythonParser.configured(System.getenv()));
    }

    public static void checkEnhancement(String enabled) {
        if ("true".equals(enabled)) {
            throw new IllegalArgumentException("MINERU_NOT_CONFIGURED: disable DOCINDEX_MINERU_ENABLED and select DOCINDEX_PARSER=mineru.");
        }
        if (!"false".equals(enabled)) {
            throw new IllegalArgumentException("DOCINDEX_MINERU_ENABLED must be true or false");
        }
    }

    public static WorkbookEvidenceReader excelReader() {
        return ServiceLoader.load(WorkbookEvidenceReader.class).findFirst().orElseThrow(() ->
                new IllegalArgumentException("DOCINDEX_XLSX_CELLS requires docindex-parser-office on the classpath"));
    }

    public static IndexPipeline configured(OcrProfile ocr, String budget) {
        try {
            return new IndexPipeline(ocr, budget == null ? DEFAULT_CHUNK_CODE_POINTS : Integer.parseInt(budget));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(BUDGET_ENV + " must be a positive integer", ex);
        }
    }

    int xlsxHeaderRows() {
        return JobArtifacts.bounded("DOCINDEX_XLSX_HEADER_ROWS", 1, 1, 32);
    }

    static java.util.Set<String> exclusions() {
        String value = System.getenv("DOCINDEX_PDF_EXCLUSIONS");
        if (value == null || value.isBlank()) return java.util.Set.of();
        var ids = java.util.Set.of(value.split(",", -1));
        new dev.docindex.core.clean.DocumentCleaner(ids);
        return ids;
    }

    public String version() {
        String identity = parserProfile() + "-clean-v1-heading-" + maxChunkCodePoints + "-structured-v5-unicode-runs-v1-512-64-manifest1-gate2-" + policy;
        if (xlsxHeaderRows() > 1) identity += "-xlsx-headers-" + xlsxHeaderRows();
        var ids = exclusions();
        if (!ids.isEmpty()) identity += "-exclude1-" + String.join(",", new java.util.TreeSet<>(ids));
        // Keep existing accepted jobs valid. Only compact identities too long to have been accepted.
        if (identity.length() <= 256) {
            return identity;
        }
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            return "pipeline-sha256-" + java.util.HexFormat.of().formatHex(
                    digest.digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    // The original Linux profile hashes glibc followed by musl. A glibc-only distribution
    // can reuse that identity only for the exact bytes from the locked Xberg 1.5.4 JAR.
    public static String slimLinuxDigest(String arch, String sha256) {
        if (arch.equals("x86_64") && sha256.equals("84be533c963fd6a0c31339c959e5bdb2df6c2323d13b73387df9094b898d8320"))
            return "03e02d7e9f9baec5b74b4c2fae440ad3da9e087d91d08e25b42dc7fb69bbe331";
        if (arch.equals("aarch64") && sha256.equals("be6355a4185936823f9700d62fbed5eb65f3e5f3f102dcca8d6974c94cf25969"))
            return "428d70401e4225043718e6954513d15ac8b24694b1bd943b67abab33e844052a";
        throw new IllegalArgumentException("NATIVE_LOAD_FAILED: unexpected Xberg Linux library for " + arch);
    }

    // Hash the packaged native binaries for this platform once, without loading them in the parent JVM.
    private static final class NativeBuild {
        private static String id;

        static synchronized String id() {
            if (id == null) {
                id = identify();
            }
            return id;
        }

        private static void verifyOverride(String resource, String override) throws IOException {
            if (override == null || override.isBlank()) return;
            var file = java.nio.file.Path.of(override);
            if (!file.isAbsolute() || !java.nio.file.Files.isRegularFile(file)) {
                throw new IOException("Absolute Xberg native library file required");
            }
            try (var expected = IndexPipeline.class.getClassLoader().getResourceAsStream(resource.substring(1));
                 var actual = java.nio.file.Files.newInputStream(file)) {
                byte[] buffer = new byte[65536];
                byte[] other = new byte[buffer.length];
                int count;
                while ((count = expected.readNBytes(buffer, 0, buffer.length)) != 0) {
                    if (actual.readNBytes(other, 0, count) != count
                            || !java.util.Arrays.equals(buffer, 0, count, other, 0, count)) {
                        throw new IOException("Mismatched Xberg native library");
                    }
                }
                if (actual.read() != -1) throw new IOException("Mismatched Xberg native library");
            }
        }

        private static String identify() {
            String arch = switch (System.getProperty("os.arch")) {
                case "amd64", "x86_64" -> "x86_64";
                case "aarch64", "arm64" -> "aarch64";
                default -> throw new IllegalArgumentException("NATIVE_LOAD_FAILED: unsupported Xberg architecture");
            };
            String os = System.getProperty("os.name");
            String platform = os.startsWith("Windows") ? "windows" : os.startsWith("Mac") ? "macos" : "linux";
            String suffix = platform.equals("macos") && arch.equals("aarch64") ? "arm64" : arch;
            String filename = System.mapLibraryName("xberg_ffi");
            try {
                try (var metadata = IndexPipeline.class.getClassLoader().getResourceAsStream("META-INF/maven/io.xberg/xberg/pom.properties")) {
                    var properties = new java.util.Properties();
                    if (metadata != null) properties.load(metadata);
                    if (!"1.5.4".equals(properties.getProperty("version"))) {
                        throw new IllegalArgumentException("NATIVE_LOAD_FAILED: expected Xberg 1.5.4 metadata");
                    }
                }
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                var builds = platform.equals("linux") ? java.util.List.of("linux", "linux-musl")
                        : java.util.List.of(platform);
                for (var build : builds) {
                    String path = "/natives/" + build + "-" + suffix + "/" + filename;
                    try (var input = IndexPipeline.class.getClassLoader().getResourceAsStream(path.substring(1))) {
                        if (input == null && build.equals("linux-musl")
                                && IndexPipeline.class.getClassLoader().getResource("META-INF/jdocindex/linux-" + arch) != null) {
                            return "linux-" + arch + "-" + slimLinuxDigest(arch,
                                    java.util.HexFormat.of().formatHex(digest.digest()));
                        }
                        if (input == null) {
                            throw new IllegalArgumentException("NATIVE_LOAD_FAILED: missing bundled Xberg native build for " + build);
                        }
                        if (build.equals(platform)) {
                            verifyOverride(path, System.getenv("XBERG_FFI_LIB_PATH"));
                            verifyOverride(path, System.getProperty("xberg_ffi.library.path"));
                        }
                        new java.security.DigestInputStream(input, digest).transferTo(java.io.OutputStream.nullOutputStream());
                    }
                }
                return platform + "-" + arch + "-" + java.util.HexFormat.of().formatHex(digest.digest());
            } catch (IOException | java.security.NoSuchAlgorithmException ex) {
                throw new IllegalArgumentException("NATIVE_LOAD_FAILED: cannot identify the bundled Xberg native build", ex);
            }
        }
    }

    boolean directUtf8() {
        if (external != null) return false;
        return switch (System.getenv().getOrDefault("DOCINDEX_DIRECT_UTF8", "false")) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("DOCINDEX_DIRECT_UTF8 must be true or false");
        };
    }

    boolean pdfLayout() {
        return dualOcr() || external != null && external.backend().equals("pdf-layout");
    }

    boolean dualOcr() {
        return external != null && external.backend().equals("pdf-layout-dual");
    }

    static boolean structuredText() {
        return switch (System.getenv().getOrDefault("DOCINDEX_EVIDENCE_PROFILE", "legacy")) {
            case "legacy" -> false;
            case "structured-v1" -> true;
            default -> throw new IllegalArgumentException("Unknown DOCINDEX_EVIDENCE_PROFILE");
        };
    }

    public String parserProfile() {
        if (!structuredText()) return baseProfile();
        if (policy != ReviewPolicy.MANUAL || external != null && !pdfLayout()) {
            throw new IllegalArgumentException("Structured text requires manual review and the built-in text parser");
        }
        return baseProfile() + "-text-structured-v1";
    }

    private String baseProfile() {
        if (pdfLayout()) return external.profile() + "-" + DEFAULT.baseProfile();
        if (external != null) return external.profile();
        try {
            var temp = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"));
            if (!java.nio.file.Files.isDirectory(temp)) {
                throw new IllegalArgumentException("NATIVE_LOAD_FAILED: java.io.tmpdir must be a writable directory");
            }
        } catch (java.nio.file.InvalidPathException failure) {
            throw new IllegalArgumentException("NATIVE_LOAD_FAILED: invalid java.io.tmpdir", failure);
        }
        String base = "xberg-1.5.4-markdown-ir2-v18-" + NativeBuild.id();
        if (directUtf8()) base += "-direct-utf8-v1";
        var verifier = ServiceLoader.load(PdfBlankPageVerifier.class).findFirst();
        if (verifier.isPresent()) {
            base += "-" + verifier.get().version();
        }
        if (excelProvider != null) {
            base += "-" + excelProvider;
        }
        return ocr.enabled() ? base + "-pdf-text-first2-deskew1-tesseract-" + ocr.digest() : base;
    }
}
