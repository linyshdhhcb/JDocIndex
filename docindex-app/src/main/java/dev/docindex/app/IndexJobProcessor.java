package dev.docindex.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.core.parser.FrozenIndexDocument;
import dev.docindex.core.parser.FrozenIndexDocument.Prepared;
import dev.docindex.core.parser.LocalDocumentProcessor;
import dev.docindex.core.parser.ParserWorkerException;
import dev.docindex.embedding.ollama.OllamaEmbeddingClient;
import dev.docindex.store.postgres.PostgresEmbeddingCache.Purpose;
import dev.docindex.store.postgres.PostgresEmbeddingCache.Value;
import dev.docindex.store.postgres.PostgresIndexWork;
import dev.docindex.store.postgres.PostgresIndexWork.Attempt;
import dev.docindex.store.postgres.PostgresIndexWork.Claim;
import dev.docindex.store.postgres.PostgresIndexWork.IndexedChunk;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class IndexJobProcessor {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int BATCH_SIZE = 16;
    private final PostgresIndexWork work;
    private final LocalDocumentProcessor processor;
    private final JobEmbeddings embedding;
    private final Path snapshotRoot;
    private final Path artifactRoot;
    private final String pipelineVersion;

    IndexJobProcessor(PostgresIndexWork work, LocalDocumentProcessor processor, OllamaEmbeddingClient embedding,
                      Path dataRoot, String pipelineVersion) {
        this(work, processor, JobEmbeddings.nativeClient(embedding), dataRoot, pipelineVersion);
    }

    IndexJobProcessor(PostgresIndexWork work, LocalDocumentProcessor processor, JobEmbeddings embedding,
                      Path dataRoot, String pipelineVersion) {
        this.work = work;
        this.processor = processor;
        this.embedding = embedding;
        this.snapshotRoot = dataRoot.resolve("snapshots");
        this.artifactRoot = dataRoot.resolve("artifacts");
        this.pipelineVersion = pipelineVersion;
    }

    void execute(Claim claim) throws SQLException, IOException, InterruptedException {
        try (var lease = work.protect(claim.jobId())) {
            if (lease == null) throw new IOException("Generation under maintenance");
            executeProtected(claim);
        }
    }

    private void executeProtected(Claim claim) throws SQLException, IOException, InterruptedException {
        var attempt = work.begin(claim);
        if (attempt == null) {
            return;
        }
        if (!attempt.matchesPipeline(pipelineVersion)) {
            throw new IOException("Accepted generation uses a different pipeline version");
        }
        var collection = attempt.collection();
        var scope = new Scope(collection.namespace(), collection.name(), attempt.sourceId().toString(),
                attempt.generation());
        if (attempt.checkpoint() == null) {
            var input = attempt.input();
            var snapshot = FrozenIndexDocument.snapshot(snapshotRoot, input.reference(), input.name(),
                    input.bytes(), input.hash());
            Path output;
            try {
                output = parseWhileOwned(attempt, snapshot, scope);
                if (output == null) return;
            } catch (ParserWorkerException failure) {
                var rejection = failure.rejection();
                if (rejection.isEmpty()) {
                    throw failure;
                }
                work.rejectParserInput(attempt, rejection.get());
                return;
            }
            var prepared = FrozenIndexDocument.read(artifactRoot, output.getFileName().toString(), scope, input.hash());
            if (processor.policy() != prepared.policy()) {
                throw new IOException("Review policy changed during processing");
            }
            work.prepare(attempt, prepared.artifactRef(), prepared.manifestHash(), prepared.qualityHash(),
                    prepared.chunks().size(), prepared.reviewable(), prepared.automatic() ? prepared.policy() : null);
            return;
        }

        var prepared = approvedArtifacts(attempt, scope);
        var chunks = prepared.chunks();
        var profile = embedding.bind(collection);
        for (int cursor = attempt.checkpoint().completedChunks(); cursor < chunks.size(); cursor += BATCH_SIZE) {
            if (!work.current(attempt)) return;
            var batch = chunks.subList(cursor, Math.min(cursor + BATCH_SIZE, chunks.size()));
            var cached = work.cache().lookup(collection, Purpose.DOCUMENT,
                    batch.stream().map(DocumentChunk::embeddingInputSha256).toList());
            var missing = new java.util.LinkedHashMap<String, String>();
            for (var chunk : batch) {
                if (!cached.containsKey(chunk.embeddingInputSha256())) {
                    missing.putIfAbsent(chunk.embeddingInputSha256(), chunk.embeddingInput());
                }
            }
            var computed = new java.util.HashMap<String, Value>();
            if (!missing.isEmpty()) {
                try {
                    var result = embedding.embedMeasured(profile, List.copyOf(missing.values()));
                    int i = 0;
                    for (String key : missing.keySet()) {
                        computed.put(key, new Value(result.vectors().get(i++), result.actualTokens()));
                    }
                } catch (JobEmbeddings.TooLong failure) {
                    work.rejectOversizedInput(attempt);
                    return;
                }
            }
            var entries = new ArrayList<IndexedChunk>(batch.size());
            for (int offset = 0; offset < batch.size(); offset++) {
                var chunk = batch.get(offset);
                String hash = chunk.embeddingInputSha256();
                var value = cached.getOrDefault(hash, computed.get(hash));
                if (value.actualTokens() != null && collection.maxInputTokens() != null
                        && value.actualTokens() > collection.maxInputTokens()) {
                    work.rejectOversizedInput(attempt);
                    return;
                }
                var counts = new java.util.LinkedHashMap<String, Object>();
                counts.put("estimatedTokens", chunk.estimatedTokens());
                counts.put("actualTokens", value.actualTokens());
                counts.put("cacheHit", cached.containsKey(hash));
                counts.put("maxInputTokens", collection.maxInputTokens());
                String provenance = JSON.writeValueAsString(Map.of(
                        "tokens", counts,
                        "qualityConclusion", prepared.conclusion(),
                        "limitations", prepared.warnings(),
                        "precision", "MARKDOWN_UTF16",
                        "artifactRef", prepared.artifactRef(),
                        "sourceRanges", chunk.sourceRanges(),
                        "kind", chunk.kind(),
                        "codeLanguage", java.util.Objects.toString(chunk.codeLanguage(), ""),
                        "headingPath", chunk.headingPath(),
                        "inputSha256", attempt.input().hash()));
                entries.add(new IndexedChunk(chunk.id(), chunk.text(), provenance, value.vector()));
            }
            if (!work.append(attempt, cursor, entries, computed)) {
                return;
            }
        }
        approvedArtifacts(attempt, scope);
        var input = attempt.input();
        FrozenIndexDocument.snapshot(snapshotRoot, input.reference(), input.name(), input.bytes(), input.hash());
        embedding.verifyProfile(profile);
        work.publish(attempt);
    }

    private Path parseWhileOwned(Attempt attempt, dev.docindex.api.InputSnapshot snapshot, Scope scope)
            throws IOException, InterruptedException, SQLException {
        // Interrupting this task also stops the supervised native child and its descendants.
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var parse = executor.submit(() ->
                    processor.processSnapshot(snapshot, artifactRoot, scope, attempt.collection().maxInputTokens()));
            try {
                while (true) {
                    try {
                        return parse.get(1, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (java.util.concurrent.TimeoutException pending) {
                        if (!work.current(attempt)) return null;
                    }
                }
            } catch (java.util.concurrent.ExecutionException failure) {
                if (failure.getCause() instanceof IOException io) throw io;
                if (failure.getCause() instanceof InterruptedException stop) throw stop;
                if (failure.getCause() instanceof RuntimeException problem) throw problem;
                if (failure.getCause() instanceof Error error) throw error;
                throw new IOException("Parser execution failed", failure.getCause());
            } finally {
                parse.cancel(true);
            }
        }
    }

    private Prepared approvedArtifacts(Attempt attempt, Scope scope) throws IOException {
        var checkpoint = attempt.checkpoint();
        if (!checkpoint.approved() || !checkpoint.reviewable()) {
            throw new IOException("This generation has no valid review approval");
        }
        var artifact = FrozenIndexDocument.read(artifactRoot, checkpoint.artifactRef(), scope, attempt.input().hash());
        if (!artifact.reviewable() || processor.policy() != artifact.policy() || !checkpoint.manifestHash().equals(artifact.manifestHash())
                || !checkpoint.qualityHash().equals(artifact.qualityHash())
                || checkpoint.chunkCount() != artifact.chunks().size()) {
            throw new IOException("Frozen artifacts changed after review");
        }
        return artifact;
    }
}
