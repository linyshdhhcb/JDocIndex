package dev.docindex.rag.adapters;

import dev.docindex.rag.Bm25;
import dev.docindex.rag.Retrieval;
import dev.docindex.rag.ChunkStrategy;
import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.Passage;
import dev.docindex.rag.VectorStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.*;

/**
 * Single-owner catalog. One atomic file per source and one redo record per catalog.
 * Publication and vector reads are serialized so no query can observe partial writes.
 */
public final class RagIndex implements AutoCloseable {
    private record Header(int version, String scopeHash, String physical) {}
    private record Source(String key, long revision, String text, List<ChunkStrategy.Span> spans) {}
    public record Result(Passage passage, double score) {}
    private final Path root;
    private final FileChannel owner;
    private final EmbeddingModel model;
    private final VectorStore store;
    private final Map<String, Source> sources = new HashMap<>();
    private final Map<UUID, Passage> active = new HashMap<>();
    private final String physical;
    public enum Recovery { REPLAY, ROLLBACK }
    public record Stats(int sources, int tombstones, int passages, boolean pending, long projectedBatches,
                        long completedWrites, long rollbacks) {}
    private long projectedBatches;
    private long completedWrites;
    private long rollbacks;
    private boolean pending;

    public synchronized Stats stats() {
        int deleted = (int) sources.values().stream().filter(s -> s.spans.isEmpty()).count();
        return new Stats(sources.size() - deleted, deleted, active.size(), pending, projectedBatches,
                completedWrites, rollbacks);
    }
    private Bm25 lexical;

    /** Scope includes tenant, logical collection and backend deployment. Use one private directory per scope. */
    public static RagIndex open(Path directory, String scope, EmbeddingModel model, VectorStore.Factory factory)
            throws IOException, InterruptedException {
        return open(directory, scope, model, factory, Recovery.REPLAY);
    }

    public static RagIndex open(Path directory, String scope, EmbeddingModel model, VectorStore.Factory factory,
                                Recovery recovery) throws IOException, InterruptedException {
        Objects.requireNonNull(recovery);
        if (scope.isBlank()) throw new IllegalArgumentException("scope required");
        Files.createDirectories(directory);
        var channel = FileChannel.open(directory.resolve("owner.lock"), CREATE, WRITE);
        try {
            if (channel.tryLock() == null) throw new IOException("catalog in use");
            return new RagIndex(directory, scope, model, factory, channel, recovery);
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            try { channel.close(); } catch (IOException close) { e.addSuppressed(close); }
            throw e;
        }
    }

    private RagIndex(Path root, String scope, EmbeddingModel model, VectorStore.Factory factory, FileChannel owner,
                     Recovery recovery)
            throws IOException, InterruptedException {
        this.root = root;
        this.owner = owner;
        this.model = model;
        String hash = digest(scope, model.identity(), Integer.toString(model.dimensions()));
        Path header = root.resolve("catalog.json");
        if (!Files.exists(header)) {
            try (var children = Files.list(root)) {
                if (children.anyMatch(p -> !Set.of("owner.lock", "stage.tmp").contains(p.getFileName().toString()))) {
                    throw new IOException("missing catalog header");
                }
            }
            write(header, new Header(1, hash, "di_" + UUID.randomUUID().toString().replace("-", "")));
        }
        var profile = read(header, Header.class);
        if (profile.version != 1 || !hash.equals(profile.scopeHash)) throw new IOException("incompatible catalog");
        physical = VectorStore.collectionName(profile.physical);
        // Mark before provisioning so a crash after remote creation cannot hide an empty replacement.
        var opening = root.resolve("opening.json");
        boolean interruptedOpen = Files.exists(opening);
        // A create request may succeed remotely before its response is lost.
        write(opening, profile);
        store = Objects.requireNonNull(factory.open(physical, model.dimensions()));
        // A failed connection must not schedule a billable replay. A confirmed replacement does.
        Path replay = root.resolve("replay.json");
        if (store.createdOnOpen()) write(replay, profile);
        try (var files = Files.newDirectoryStream(root, "*.source")) {
            for (var file : files) {
                var source = read(file, Source.class);
                if (!path(source.key).equals(file)) throw new IOException("source key mismatch");
                validate(source);
                activate(source);
                if (!store.persistent()) project(source);
            }
        }
        pending = Files.exists(journal()) || Files.exists(undo());
        if (Files.exists(journal()) && Files.exists(undo())) throw new IOException("ambiguous journal");
        if (pending && recovery == Recovery.ROLLBACK) rollbackPending();
        else recover();
        if (store.persistent() && (Files.exists(replay) || interruptedOpen && store instanceof VectorStore.Inspectable) && !sources.isEmpty()) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.INFO,
                    "Checking projection after interrupted open or vector collection creation");
            if (store instanceof VectorStore.Inspectable) reconcile(true);
            else rebuild();
        }
        Files.deleteIfExists(replay);
        Files.deleteIfExists(opening);
    }

    public String collection() { return physical; }

    public synchronized boolean put(String key, long revision, String text, ChunkStrategy strategy)
            throws IOException, InterruptedException {
        ready();
        if (text.isBlank()) throw new IllegalArgumentException("use delete for empty sources");
        return change(new Source(key, revision, text, ChunkStrategy.checked(strategy, text)));
    }

    public synchronized boolean delete(String key, long revision) throws IOException, InterruptedException {
        return change(new Source(key, revision, "", List.of()));
    }

    private void validate(Source source) throws IOException, InterruptedException {
        if (source.key.isBlank() || source.key.length() > 1024 || source.revision < 1
                || !UTF_8.newEncoder().canEncode(source.key) || !UTF_8.newEncoder().canEncode(source.text)) {
            throw new IllegalArgumentException("invalid source or revision");
        }
        ChunkStrategy.checked(_ -> source.spans, source.text);
    }

    private boolean change(Source source) throws IOException, InterruptedException {
        ready();
        validate(source);
        var old = sources.get(source.key);
        if (source.equals(old)) return false;
        if (old != null && source.revision <= old.revision) throw new IllegalArgumentException("conflicting revision");
        write(journal(), source);
        pending = true;
        recover();
        return true;
    }

    /** Replay is safe after a lost acknowledgment, a partial batch or a process restart. */
    public synchronized void recover() throws IOException, InterruptedException {
        if (!owner.isOpen()) throw new IllegalStateException("closed");
        if (!pending) return;
        if (Files.exists(undo())) {
            rollbackPending();
            return;
        }
        var next = read(journal(), Source.class);
        validate(next);
        var old = sources.get(next.key);
        if (old != null && next.revision <= old.revision) throw new IOException("stale journal");
        project(next);
        if (old != null) remove(old);
        Files.move(journal(), path(next.key), ATOMIC_MOVE, REPLACE_EXISTING);
        activate(next);
        pending = false;
        completedWrites++;
    }

    /** Persist the direction before compensation. A crash during rollback must never resume the failed update. */
    public synchronized void rollbackPending() throws IOException, InterruptedException {
        if (!owner.isOpen()) throw new IllegalStateException("closed");
        if (!pending) return;
        if (!Files.exists(undo())) Files.move(journal(), undo(), ATOMIC_MOVE);
        var rejected = read(undo(), Source.class);
        validate(rejected);
        var old = sources.get(rejected.key);
        if (old != null) {
            if (old.revision >= rejected.revision) throw new IOException("stale rollback");
            project(old);
        }
        remove(rejected);
        Files.delete(undo());
        pending = false;
        rollbacks++;
    }

    private void remove(Source source) throws IOException, InterruptedException {
        for (int i = 0; i < source.spans.size();) {
            int count = Math.min(128, source.spans.size() - i);
            var batch = new ArrayList<UUID>(count);
            for (int j = 0; j < count; j++) batch.add(id(source, i++));
            store.delete(List.copyOf(batch));
        }
    }

    public record Audit(long checked, long missing, long repaired) {}

    /** Checks presence only. No embedding or writes in preview mode. Recheck after each repair batch. */
    public synchronized Audit reconcile(boolean repair) throws IOException, InterruptedException {
        ready();
        if (!(store instanceof VectorStore.Inspectable probe))
            throw new UnsupportedOperationException("store cannot verify IDs");
        long checked = 0, missing = 0;
        int size = Math.min(64, model.batchSize());
        for (var source : sources.values()) {
            for (int from = 0; from < source.spans.size(); from += size) {
                var keys = new ArrayList<UUID>();
                for (int i = from; i < Math.min(from + size, source.spans.size()); i++) keys.add(id(source, i));
                var present = probe.present(List.copyOf(keys));
                if (!keys.containsAll(present)) throw new IOException("unexpected projection identifiers");
                checked += keys.size();
                if (present.size() == keys.size()) continue;
                missing += keys.size() - present.size();
                if (!repair) continue;
                var lost = new ArrayList<UUID>();
                var inputs = new ArrayList<String>();
                for (int i = 0; i < keys.size(); i++) {
                    if (present.contains(keys.get(i))) continue;
                    lost.add(keys.get(i));
                    inputs.add(source.spans.get(from + i).text(source.text));
                }
                var vectors = model.embed(List.copyOf(inputs));
                var points = new ArrayList<VectorStore.Point>();
                for (int i = 0; i < lost.size(); i++) points.add(new VectorStore.Point(lost.get(i), vectors.get(i)));
                store.upsert(List.copyOf(points));
                projectedBatches++;
                if (!probe.present(List.copyOf(lost)).containsAll(lost)) throw new IOException("repair not confirmed");
            }
        }
        return new Audit(checked, missing, repair ? missing : 0);
    }

    public synchronized void rebuild() throws IOException, InterruptedException {
        ready();
        for (var source : sources.values()) project(source);
    }

    private void project(Source source) throws IOException, InterruptedException {
        int size = Math.min(64, model.batchSize());
        for (int i = 0; i < source.spans.size(); i += size) {
            var batch = source.spans.subList(i, Math.min(i + size, source.spans.size()));
            var vectors = model.embed(batch.stream().map(span -> span.text(source.text)).toList());
            List<VectorStore.Point> points = new ArrayList<>();
            for (int j = 0; j < vectors.size(); j++) {
                points.add(new VectorStore.Point(id(source, i + j), vectors.get(j)));
            }
            store.upsert(List.copyOf(points));
            projectedBatches++;
        }
    }

    private void activate(Source source) {
        lexical = null;
        var old = sources.put(source.key, source);
        if (old != null) {
            for (int i = 0; i < old.spans.size(); i++) active.remove(id(old, i));
        }
        for (int i = 0; i < source.spans.size(); i++) {
            var id = id(source, i);
            active.put(id, new Passage(id, source.key, source.revision, source.spans.get(i), source.text));
        }
    }

    private UUID id(Source source, int ordinal) {
        var bytes = HexFormat.of().parseHex(digest(physical, source.key, Long.toString(source.revision),
                Integer.toString(ordinal)));
        var buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    public synchronized List<Result> nearest(String query, int limit) throws IOException, InterruptedException {
        ready();
        if (limit < 1 || limit > 1000 || query.isBlank() || query.length() > 8192) throw new IllegalArgumentException("invalid search");
        if (active.isEmpty()) return List.of();
        var vector = model.embed(List.of(query)).getFirst();
        var seen = new HashSet<UUID>();
        return store.search(vector, limit).stream().filter(m -> active.containsKey(m.id()) && seen.add(m.id()))
                .limit(limit).map(m -> new Result(active.get(m.id()), m.similarity())).toList();
    }

    public synchronized List<Retrieval.Hit> search(String query, int limit, int window, double vectorWeight,
                                                 double lexicalWeight, List<Retrieval.Lane> extra,
                                                 Retrieval.Reranker reranker) throws IOException, InterruptedException {
        ready();
        if (!(vectorWeight >= 0 && lexicalWeight >= 0)) throw new IllegalArgumentException("negative weight");
        var lanes = new ArrayList<Retrieval.Lane>();
        if (vectorWeight > 0) lanes.add(new Retrieval.Lane(vectorWeight, (q, k) -> active.isEmpty()
                ? List.of() : store.search(model.embed(List.of(q)).getFirst(), k)));
        if (lexicalWeight > 0) {
            if (lexical == null) lexical = new Bm25(active.values());
            lanes.add(new Retrieval.Lane(lexicalWeight, lexical));
        }
        lanes.addAll(extra);
        return Retrieval.fuse(query, limit, window, active, lanes, reranker);
    }

    private Path path(String key) { return root.resolve(digest(key) + ".source"); }
    private Path undo() { return root.resolve("rollback.json"); }
    private Path journal() { return root.resolve("pending.json"); }

    private void ready() {
        if (!owner.isOpen() || pending) throw new IllegalStateException("catalog closed or recovery required");
    }

    private static String digest(String... values) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            for (var s : values) {
                var bytes = s.getBytes(UTF_8);
                sha.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                sha.update(bytes);
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private <T> T read(Path file, Class<T> type) throws IOException {
        try (var input = Files.newInputStream(file)) {
            return AdapterJson.JSON.readValue(input, type);
        }
    }

    private void write(Path file, Object value) throws IOException {
        // Never commit input that this version's JSON reader cannot replay.
        if (value instanceof Source source && source.text.length() > 16_000_000) {
            throw new IOException("source too large for a single local snapshot");
        }
        var stage = root.resolve("stage.tmp");
        try (var channel = FileChannel.open(stage, CREATE, TRUNCATE_EXISTING, WRITE)) {
            var body = ByteBuffer.wrap(AdapterJson.JSON.writeValueAsBytes(value));
            while (body.hasRemaining()) channel.write(body);
            channel.force(true);
        }
        Files.move(stage, file, ATOMIC_MOVE, REPLACE_EXISTING);
    }

    @Override public synchronized void close() throws IOException { owner.close(); }
}
