package dev.docindex.core.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.api.EmbeddingText;
import dev.docindex.api.ParsedDocument;
import dev.docindex.core.chunk.HeadingChunker;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The manifest never supplies filenames to open. The known file set is derived from the export contract. */
record ChunkManifest(int version, Scope scope, String inputSha256, String parserFingerprint,
                     Map<String, String> artifacts, List<Entry> chunks) {
    static final String NAME = "manifest.json";
    private static final int LIMIT = 64 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();

    record Entry(int ordinal, String chunkId, String textSha256, String embeddingInputSha256,
                 String sourceRangesSha256, int estimatedTokens) {}

    static void write(Path dir, ParsedDocument document, List<DocumentChunk> chunks) throws IOException {
        var files = new TreeMap<String, String>();
        for (String name : FrozenIndexDocument.ARTIFACTS) {
            files.put(name, hashFile(dir.resolve(name)));
        }
        files.put("cleaned.json", hashFile(dir.resolve("cleaned.json")));
        if (document.structure() != null && document.structure().resources() != null) {
            files.put("assets.json", hashFile(dir.resolve("assets.json")));
            for (var file : document.structure().resources().files()) {
                files.put(file.name(), file.sha256());
            }
        }
        var manifest = new ChunkManifest(1, document.scope(), document.input().sha256(), document.parserFingerprint(),
                files, entries(document.scope(), chunks));
        ParserFiles.write(dir.resolve(NAME), LIMIT, manifest);
    }

    static String verify(Path dir, Scope scope, String input, String fingerprint, Map<String, String> files,
                         List<DocumentChunk> chunks) throws IOException {
        var expected = new ChunkManifest(1, scope, input, fingerprint, files, entries(scope, chunks));
        byte[] content = JSON.writeValueAsBytes(expected);
        String hash = hash(content);
        ForkedTextParser.verifySnapshot(dir.resolve(NAME), content.length, hash);
        return hash;
    }

    private static List<Entry> entries(Scope scope, List<DocumentChunk> chunks) throws IOException {
        var entries = new ArrayList<Entry>(chunks.size());
        for (var chunk : chunks) {
            if (!HeadingChunker.chunkId(scope, entries.size()).equals(chunk.id())
                    || !(EmbeddingText.prefix(chunk.headingPath()) + chunk.text()).equals(chunk.embeddingInput())
                    || chunk.estimatedTokens() == null || chunk.estimatedTokens() != EmbeddingText.estimate(chunk.embeddingInput())
                    || chunk.kind() == null || chunk.sourceRanges().isEmpty()
                    || !hash(chunk.embeddingInput().getBytes(StandardCharsets.UTF_8)).equals(chunk.embeddingInputSha256())) {
                throw new IOException("Invalid frozen chunk identity, template or token estimate");
            }
            entries.add(new Entry(chunk.ordinal(), chunk.id(), hash(chunk.text().getBytes(StandardCharsets.UTF_8)),
                    chunk.embeddingInputSha256(), hash(JSON.writeValueAsBytes(chunk.sourceRanges())), chunk.estimatedTokens()));
        }
        return List.copyOf(entries);
    }

    static String hashFile(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > LIMIT) {
            throw new IOException("Missing or oversized frozen file");
        }
        var digest = digest();
        try (var input = new DigestInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String hash(byte[] bytes) {
        return HexFormat.of().formatHex(digest().digest(bytes));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
