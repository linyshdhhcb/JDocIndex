package dev.docindex.app;

import dev.docindex.app.jdbc.*;


import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IndexPipelineTest {
    @Test
    void inputLimitDefaultsAndBounds() {
        assertEquals(50L << 20, JobArtifacts.inputLimit(null));
        assertEquals(100L << 20, JobArtifacts.inputLimit("104857600"));
        for (var bad : List.of("0", "-1", "", "50MB", "2147483648", "99999999999999999999999")) {
            assertThrows(IllegalArgumentException.class, () -> JobArtifacts.inputLimit(bad));
        }
    }

    @Test
    void externalWorkerIsBoundToScriptAndDeployment(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var script = java.nio.file.Files.writeString(root.resolve("worker with spaces.py"), "first");
        var python = Path.of(ProcessHandle.current().info().command().orElseThrow());
        var parser = PythonParser.load("docling", python, script, "model1");
        var pipeline = new JDocIndex.Options(2048, dev.docindex.api.ReviewPolicy.MANUAL, null, "", false, parser).pipeline();
        assertEquals(List.of(python.toString(), "-I", "-B", script.toString(), "docling", parser.digest(), "probe"),
                JobArtifacts.workerCommand(pipeline, true));
        assertNotEquals(IndexPipeline.DEFAULT.version(), pipeline.version());
        assertNotEquals(parser, PythonParser.load("docling", python, script, "model2"));
        java.nio.file.Files.writeString(script, "second");
        assertNotEquals(parser, PythonParser.load("docling", python, script, "model1"));
        var custom = PythonParser.load("custom-acme", python, script, "v1");
        assertEquals("custom-acme", custom.backend());
        assertThrows(IllegalArgumentException.class, () -> PythonParser.load("custom-../x", python, script, "v1"));
        assertThrows(IllegalArgumentException.class, () -> PythonParser.load("custom", python, script, "v1"));
        assertThrows(IllegalArgumentException.class, () -> new IndexPipeline(OcrProfile.disabled(), 2048,
                null, dev.docindex.api.ReviewPolicy.ALLOW_UNPAGED, parser));
    }

    @Test
    void slimGlibcBuildsRetainBothOriginalLinuxFingerprints() throws Exception {
        for (var arch : List.of("x86_64", "aarch64")) {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            var hex = java.util.HexFormat.of();
            String slim = null;
            for (var build : List.of("linux", "linux-musl")) {
                var path = "/natives/" + build + "-" + arch + "/libxberg_ffi.so";
                try (var in = IndexPipelineTest.class.getResourceAsStream(path)) {
                    new java.security.DigestInputStream(in, digest).transferTo(java.io.OutputStream.nullOutputStream());
                }
                if (build.equals("linux")) {
                    var copy = (java.security.MessageDigest) digest.clone();
                    slim = IndexPipeline.slimLinuxDigest(arch, hex.formatHex(copy.digest()));
                }
            }
            assertEquals(hex.formatHex(digest.digest()), slim);
            assertThrows(IllegalArgumentException.class, () -> IndexPipeline.slimLinuxDigest(arch, "0".repeat(64)));
        }
    }

    @Test
    void keepsTheExistingDefaultIdentityAndSeparatesBudgetAndOcrChanges() {
        var off = OcrProfile.disabled();
        String verifier = java.util.ServiceLoader.load(dev.docindex.api.PdfBlankPageVerifier.class)
                .findFirst().map(provider -> "-" + provider.version()).orElse("");
        org.junit.jupiter.api.Assertions.assertTrue(IndexPipeline.DEFAULT.parserProfile()
                .matches("xberg-1[.]5[.]4-markdown-ir2-v17-[a-z]+-[a-z0-9_]+-[a-f0-9]{64}"
                        + java.util.regex.Pattern.quote(verifier)));
        assertEquals(IndexPipeline.DEFAULT.version(), IndexPipeline.configured(off, "2048").version());
        var smaller = IndexPipeline.configured(off, "240");
        assertEquals(240, smaller.maxChunkCodePoints());
        assertNotEquals(IndexPipeline.DEFAULT.version(), smaller.version());
        var ocr = new OcrProfile(Path.of("data"), List.of("eng"), "a".repeat(64));
        assertEquals(IndexPipeline.DEFAULT.parserProfile(), smaller.parserProfile());
        assertEquals(smaller.parserProfile() + "-pdf-text-first2-deskew1-tesseract-" + ocr.digest(),
                IndexPipeline.configured(ocr, "240").parserProfile());
    }

    @Test
    void compactsLongProfilesWithoutDroppingOcrProviderOrBudgetIdentity() {
        var ocr = new OcrProfile(Path.of("data"), List.of("eng"), "a".repeat(64));
        var other = new OcrProfile(Path.of("data"), List.of("eng"), "b".repeat(64));
        String provider = "provider-" + "x".repeat(128);
        var pipeline = new IndexPipeline(ocr, 2048, provider);
        String version = pipeline.version();
        org.junit.jupiter.api.Assertions.assertTrue(version.matches("pipeline-sha256-[a-f0-9]{64}"));
        org.junit.jupiter.api.Assertions.assertTrue(pipeline.parserProfile().contains(provider));
        assertEquals(version, new IndexPipeline(ocr, 2048, provider).version());
        assertNotEquals(version, new IndexPipeline(other, 2048, provider).version());
        assertNotEquals(version, new IndexPipeline(ocr, 2048, provider + "2").version());
        assertNotEquals(version, new IndexPipeline(ocr, 512, provider).version());
        assertEquals(IndexPipeline.DEFAULT.parserProfile() + "-clean-v1-heading-2048-structured-v5-unicode-runs-v1-512-64-manifest1-gate2-MANUAL",
                IndexPipeline.DEFAULT.version());
    }

    @Test
    void refusesToSilentlyIgnoreRequestedEnhancement() {
        IndexPipeline.checkEnhancement("false");
        var failure = assertThrows(IllegalArgumentException.class, () -> IndexPipeline.checkEnhancement("true"));
        assertEquals("MINERU_NOT_CONFIGURED", failure.getMessage().split(":")[0]);
        assertThrows(IllegalArgumentException.class, () -> IndexPipeline.checkEnhancement("auto"));
    }

    @Test
    void rejectsInvalidBudgets() {
        for (String value : List.of("", "0", "-1", "240x", "2147483648")) {
            assertThrows(IllegalArgumentException.class, () -> IndexPipeline.configured(OcrProfile.disabled(), value));
        }
    }
}
