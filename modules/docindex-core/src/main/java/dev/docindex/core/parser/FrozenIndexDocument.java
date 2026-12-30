package dev.docindex.core.parser;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.InputSnapshot;
import dev.docindex.api.ParserResources;
import dev.docindex.api.ReviewPolicy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;

/** Validates the frozen input and the exact artifacts reopened by the index worker. */
public final class FrozenIndexDocument {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final List<String> ARTIFACTS =
            List.of("parser-result.json", "parsed.json", "document.md", "chunks.jsonl", "quality-report.json");
    private static final int MAX_ARTIFACT_BYTES = 64 * 1024 * 1024;

    private FrozenIndexDocument() {
    }

    public static InputSnapshot snapshot(Path root, String ref, String name, long bytes, String hash)
            throws IOException {
        if (!ref.matches("input-[a-zA-Z0-9_-]+/document\\.[a-zA-Z0-9]{1,16}")) {
            throw new IOException("Invalid stored snapshot reference");
        }
        Path path = root.toRealPath().resolve(ref);
        if (!Files.isDirectory(path.getParent(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Stored snapshot directory is unavailable");
        }
        ForkedTextParser.verifySnapshot(path, bytes, hash);
        return new InputSnapshot(path, name, bytes, hash);
    }

    public static Prepared read(Path root, String ref, Scope scope, String inputHash) throws IOException {
        if (!ref.matches("document-[0-9a-f-]{36}")) {
            throw new IOException("Invalid stored artifact reference");
        }
        Path directory = root.toRealPath().resolve(ref);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Stored artifact directory is unavailable");
        }
        var manifest = sha256();
        var hashes = new java.util.TreeMap<String, String>();
        String parsedHash = null;
        String qualityHash = null;
        String chunksHash = null;
        String qualityJson = null;
        List<DocumentChunk> chunks = new ArrayList<>();
        for (String name : ARTIFACTS) {
            Path artifact = directory.resolve(name);
            if (!Files.isRegularFile(artifact, LinkOption.NOFOLLOW_LINKS) || Files.size(artifact) > MAX_ARTIFACT_BYTES) {
                throw new IOException("Frozen artifact missing or exceeds its size limit: " + name);
            }
            var digest = sha256();
            try (var input = new DigestInputStream(Files.newInputStream(artifact, LinkOption.NOFOLLOW_LINKS), digest)) {
                if (name.equals("chunks.jsonl")) {
                    byte[] bytes = input.readNBytes(MAX_ARTIFACT_BYTES + 1);
                    if (bytes.length > MAX_ARTIFACT_BYTES) {
                        throw new IOException("Frozen chunks exceed their size limit");
                    }
                    for (String line : new String(bytes, StandardCharsets.UTF_8).lines().toList()) {
                        chunks.add(JSON.readValue(line, DocumentChunk.class));
                    }
                } else if (name.equals("quality-report.json")) {
                    byte[] bytes = input.readNBytes(1024 * 1024 + 1);
                    if (bytes.length > 1024 * 1024) {
                        throw new IOException("Quality report exceeds its size limit");
                    }
                    qualityJson = new String(bytes, StandardCharsets.UTF_8);
                } else {
                    input.transferTo(java.io.OutputStream.nullOutputStream());
                }
            }
            String hash = HexFormat.of().formatHex(digest.digest());
            hashes.put(name, hash);
            manifest.update((name + " " + hash + "\n").getBytes(StandardCharsets.UTF_8));
            if (name.equals("parsed.json")) {
                parsedHash = hash;
            } else if (name.equals("chunks.jsonl")) {
                chunksHash = hash;
            } else if (name.equals("quality-report.json")) {
                qualityHash = hash;
            }
        }

        var report = JSON.readTree(qualityJson);
        if (report.has("schemaVersion") || report.has("parserFingerprint") || report.has("parsedSha256")) {
            var profile = report.path("parserProfile");
            if (report.path("schemaVersion").asInt(-1) != dev.docindex.api.ParsedDocument.SCHEMA_VERSION
                    || !profile.isTextual() || profile.asText().isBlank()
                    || !LocalDocumentProcessor.fingerprint(inputHash, profile.asText())
                            .equals(report.path("parserFingerprint").asText())
                    || !report.path("parsedSha256").asText().equals(parsedHash)) {
                throw new IOException("Frozen document identity or digest does not match the report");
            }
        }
        if (report.hasNonNull("cleaning")) {
            Path cleaned = directory.resolve("cleaned.json");
            String hash = report.path("cleaning").path("sha256").asText();
            if (!Files.isRegularFile(cleaned, LinkOption.NOFOLLOW_LINKS) || Files.size(cleaned) > MAX_ARTIFACT_BYTES) {
                throw new IOException("Missing or oversized cleaning audit");
            }
            ForkedTextParser.verifySnapshot(cleaned, Files.size(cleaned), hash);
            hashes.put("cleaned.json", hash);
            manifest.update(("cleaned.json " + hash + "\n").getBytes(StandardCharsets.UTF_8));
        }
        var imageCount = report.path("capabilities").path("images");
        if (!imageCount.isMissingNode() && !imageCount.isNull()) {
            var resources = ParserFiles.read(directory.resolve("assets.json"), 1024 * 1024, ParserResources.class);
            if (!imageCount.isInt() || imageCount.intValue() != resources.images().size()) {
                throw new IOException("Frozen image count does not match quality report");
            }
            hashes.put("assets.json", ChunkManifest.hashFile(directory.resolve("assets.json")));
            for (var file : resources.files()) {
                hashes.put(file.name(), file.sha256());
                ForkedTextParser.verifySnapshot(directory.resolve(file.name()), file.bytes(), file.sha256());
            }
            manifest.update(JSON.writeValueAsBytes(resources));
        }
        boolean structured = report.path("parserProfile").asText().endsWith(StructuredText.SUFFIX);
        var evidence = report.path("evidence");
        if (structured != report.has("evidence") || structured && (
                !"structured-v1".equals(evidence.path("profile").textValue())
                || !hashes.get("document.md").equals(evidence.path("documentSha256").textValue())
                || !JSON.valueToTree(List.of("headingPath", "text")).equals(evidence.path("embeddingFields"))
                || !evidence.path("issues").isArray()
                || !"MANUAL".equals(report.path("reviewPolicy").textValue())
                || !evidence.path("issues").isEmpty() && !"FAILED".equals(report.path("conclusion").textValue()))) {
            throw new IOException("Frozen text evidence does not match the report");
        }
        var declaredChunks = report.path("chunks");
        if (!inputHash.equals(report.path("inputSha256").asText()) || !chunksHash.equals(declaredChunks.path("sha256").asText())
                || !scope.equals(JSON.treeToValue(declaredChunks.path("scope"), Scope.class))
                || !report.path("warnings").isArray()
                || !report.path("provenance").asText().equals("MARKDOWN_UTF16")
                || chunks.size() != declaredChunks.path("count").asInt(-1)) {
            throw new IOException("Frozen artifacts do not match their quality report");
        }
        var ids = new HashSet<String>();
        for (int i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            if (chunk.ordinal() != i || chunk.id() == null || !ids.add(chunk.id()) || chunk.text().isBlank()
                    || chunk.embeddingInput().isBlank() || chunk.sourceRanges().isEmpty()
                    || !HexFormat.of().formatHex(sha256().digest(chunk.embeddingInput().getBytes(StandardCharsets.UTF_8)))
                            .equals(chunk.embeddingInputSha256())) {
                throw new IOException("Invalid frozen chunk identity or embedding input");
            }
        }
        var warnings = report.path("warnings").valueStream().map(node -> node.asText()).toList();
        ReviewPolicy policy;
        try {
            policy = ReviewPolicy.valueOf(report.path("reviewPolicy").asText("MANUAL"));
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid frozen review policy", failure);
        }
        String conclusion = QualityGate.conclusion(policy, warnings);
        String hash;
        if (report.has("gateVersion") || report.hasNonNull("cleaning")) {
            if (!QualityGate.VERSION.equals(report.path("gateVersion").asText())
                    || !conclusion.equals(report.path("conclusion").asText()) || !report.hasNonNull("cleaning")
                    || chunks.isEmpty() && !"FAILED".equals(conclusion)) {
                throw new IOException("Frozen report does not match the current quality gate");
            }
            hash = ChunkManifest.verify(directory, scope, inputHash, report.path("parserFingerprint").asText(), hashes, chunks);
        } else {
            if (!"REVIEW_REQUIRED".equals(report.path("conclusion").asText())) {
                throw new IOException("Unsupported legacy quality report");
            }
            hash = HexFormat.of().formatHex(manifest.digest());
        }
        return new Prepared(ref, hash, qualityHash, List.copyOf(chunks), !chunks.isEmpty() && !"FAILED".equals(conclusion),
                policy, conclusion, warnings);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    public record Prepared(String artifactRef, String manifestHash, String qualityHash,
                           List<DocumentChunk> chunks, boolean reviewable, ReviewPolicy policy, String conclusion,
                           List<String> warnings) {
        public boolean automatic() {
            return reviewable && ("PASS".equals(conclusion) || "PASS_WITH_WARNINGS".equals(conclusion));
        }
    }
}
