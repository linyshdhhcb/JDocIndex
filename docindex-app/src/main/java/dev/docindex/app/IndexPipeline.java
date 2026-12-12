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

        private static String identify() {
            String arch = switch (System.getProperty("os.arch")) {
                case "amd64", "x86_64" -> "x86_64";
                case "aarch64", "arm64" -> "aarch64";
                default -> throw new IllegalArgumentException("Unsupported Xberg architecture");
            };
            String os = System.getProperty("os.name");
            String platform = os.startsWith("Windows") ? "windows" : os.startsWith("Mac") ? "macos" : "linux";
            String suffix = platform.equals("macos") && arch.equals("aarch64") ? "arm64" : arch;
            String filename = System.mapLibraryName("xberg_ffi");
            try {
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                var builds = platform.equals("linux") ? java.util.List.of("linux", "linux-musl")
                        : java.util.List.of(platform);
                for (var build : builds) {
                    String path = "/natives/" + build + "-" + suffix + "/" + filename;
                    try (var input = IndexPipeline.class.getResourceAsStream(path)) {
                        if (input == null) {
                            throw new IllegalArgumentException("Missing bundled Xberg native build for " + build);
                        }
                        new java.security.DigestInputStream(input, digest).transferTo(java.io.OutputStream.nullOutputStream());
                    }
                }
                return platform + "-" + arch + "-" + java.util.HexFormat.of().formatHex(digest.digest());
            } catch (IOException | java.security.NoSuchAlgorithmException ex) {
                throw new IllegalArgumentException("Cannot identify the bundled Xberg native build", ex);
            }
        }
    }

    String parserProfile() {
        String base = "xberg-1.5.4-markdown-ir2-v14-" + NativeBuild.id();
        var verifier = ServiceLoader.load(PdfBlankPageVerifier.class).findFirst();
        if (verifier.isPresent()) {
            base += "-" + verifier.get().version();
        }
        if (excelProvider != null) {
            base += "-" + excelProvider;
        }
        return ocr.enabled() ? base + "-pdf-text-first1-tesseract-" + ocr.digest() : base;
    }
}
