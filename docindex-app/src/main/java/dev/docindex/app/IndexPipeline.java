package dev.docindex.app;

import dev.docindex.api.WorkbookEvidenceReader;
import dev.docindex.api.ReviewPolicy;
import dev.docindex.api.PdfBlankPageVerifier;

import java.io.IOException;
import java.util.ServiceLoader;
import java.util.Objects;

/** Content-affecting settings shared by local processing, ingest identity and the worker. */
record IndexPipeline(OcrProfile ocr, int maxChunkCodePoints, String excelProvider, ReviewPolicy policy) {
    IndexPipeline(OcrProfile ocr, int maxChunkCodePoints, String excelProvider) {
        this(ocr, maxChunkCodePoints, excelProvider, ReviewPolicy.MANUAL);
    }

    IndexPipeline(OcrProfile ocr, int maxChunkCodePoints) {
        this(ocr, maxChunkCodePoints, null);
    }

    static final int DEFAULT_CHUNK_CODE_POINTS = 2048;
    static final IndexPipeline DEFAULT = new IndexPipeline(OcrProfile.disabled(), DEFAULT_CHUNK_CODE_POINTS);
    private static final String BUDGET_ENV = "DOCINDEX_CHUNK_MAX_CODE_POINTS";

    IndexPipeline {
        Objects.requireNonNull(ocr);
        Objects.requireNonNull(policy);
        if (maxChunkCodePoints < 1) {
            throw new IllegalArgumentException(BUDGET_ENV + " must be a positive integer");
        }
    }

    static IndexPipeline fromEnvironment() throws IOException {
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
        return new IndexPipeline(pipeline.ocr(), pipeline.maxChunkCodePoints(), provider, policy);
    }

    static void checkEnhancement(String enabled) {
        if ("true".equals(enabled)) {
            throw new IllegalArgumentException("MINERU_NOT_CONFIGURED: this build only supports local Xberg"
                    + " and optional Tesseract. Disable DOCINDEX_MINERU_ENABLED for manual review.");
        }
        if (!"false".equals(enabled)) {
            throw new IllegalArgumentException("DOCINDEX_MINERU_ENABLED must be true or false");
        }
    }

    static WorkbookEvidenceReader excelReader() {
        return ServiceLoader.load(WorkbookEvidenceReader.class).findFirst().orElseThrow(() ->
                new IllegalArgumentException("DOCINDEX_XLSX_CELLS requires docindex-parser-office on the classpath"));
    }

    static IndexPipeline configured(OcrProfile ocr, String budget) {
        try {
            return new IndexPipeline(ocr, budget == null ? DEFAULT_CHUNK_CODE_POINTS : Integer.parseInt(budget));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(BUDGET_ENV + " must be a positive integer", ex);
        }
    }

    String version() {
        String identity = parserProfile() + "-clean-v1-heading-" + maxChunkCodePoints + "-structured-v5-unicode-runs-v1-512-64-manifest1-gate2-" + policy;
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
            try (var expected = IndexPipeline.class.getResourceAsStream(resource);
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
                try (var metadata = IndexPipeline.class.getResourceAsStream("/META-INF/maven/io.xberg/xberg/pom.properties")) {
                    var properties = new java.util.Properties();
                    if (metadata != null) properties.load(metadata);
                    if (!"1.5.4".equals(properties.getProperty("version"))) {
                        throw new IllegalArgumentException("NATIVE_LOAD_FAILED: expected the original Xberg 1.5.4 JAR");
                    }
                }
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                var builds = platform.equals("linux") ? java.util.List.of("linux", "linux-musl")
                        : java.util.List.of(platform);
                for (var build : builds) {
                    String path = "/natives/" + build + "-" + suffix + "/" + filename;
                    try (var input = IndexPipeline.class.getResourceAsStream(path)) {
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

    String parserProfile() {
        try {
            var temp = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"));
            if (!java.nio.file.Files.isDirectory(temp)) {
                throw new IllegalArgumentException("NATIVE_LOAD_FAILED: java.io.tmpdir must be a writable directory");
            }
        } catch (java.nio.file.InvalidPathException failure) {
            throw new IllegalArgumentException("NATIVE_LOAD_FAILED: invalid java.io.tmpdir", failure);
        }
        String base = "xberg-1.5.4-markdown-ir2-v15-" + NativeBuild.id();
        var verifier = ServiceLoader.load(PdfBlankPageVerifier.class).findFirst();
        if (verifier.isPresent()) {
            base += "-" + verifier.get().version();
        }
        if (excelProvider != null) {
            base += "-" + excelProvider;
        }
        return ocr.enabled() ? base + "-pdf-text-first1-deskew1-tesseract-" + ocr.digest() : base;
    }
}
