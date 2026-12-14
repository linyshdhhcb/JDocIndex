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
 * Queries share a read lock. Writes and close wait for active readers.
 * Encoders, vector searches and ranking callbacks must support concurrent reads.
 * Do not mutate this catalog from a query callback.
 */
public final class RagIndex implements AutoCloseable, dev.docindex.rag.RevisionStore {
    private record Header(int version, String scopeHash, String physical) {}
    private record Source(String key, long revision, String text, List<ChunkStrategy.Span> spans, List<UUID> ids) {
        Source(String key, long revision, String text, List<ChunkStrategy.Span> spans) {
            this(key, revision, text, spans, null);
        }
    }
    public record Result(Passage passage, double score) {}
    public record Limits(long maxPassages, long maxTextBytes, long maxWorkingBytes) {
        public Limits(long maxPassages, long maxTextBytes) {
            this(maxPassages, maxTextBytes, Long.MAX_VALUE);
        }
        public Limits {
            if (maxPassages < 1 || maxTextBytes < 1 || maxWorkingBytes < 1) throw new IllegalArgumentException("positive catalog limits required");
        }
        public static Limits unlimited() { return new Limits(Long.MAX_VALUE, Long.MAX_VALUE); }
    }

    private final Limits limits;
    private final boolean lazy;
    private final Map<String, Integer> lengths = new HashMap<>();
    private final Map<String, String> digests = new HashMap<>();

    private Source load(Source meta) throws IOException {
        if (meta == null || meta.text != null) return meta;
        var source = read(path(meta.key), Source.class);
        if (!meta.key.equals(source.key) || meta.revision != source.revision || !meta.spans.equals(source.spans)
                || !Objects.equals(meta.ids, source.ids) || !digests.get(meta.key).equals(digest(source.text)))
            throw new IOException("Catalog source changed outside the writer");
        return source;
    }

    private Passage resolve(UUID id, Map<String, String> bodies) throws IOException {
        var p = active.get(id);
        if (!lazy) return p;
        String body = bodies.get(p.source());
        if (body == null) {
            if (limits.maxWorkingBytes != Long.MAX_VALUE) {
                long bytes = lengths.get(p.source());
                for (String key : bodies.keySet()) bytes += lengths.get(key);
                checkWorking(active.size(), sources.size(), bytes, 4);
            }
            body = load(sources.get(p.source())).text;
            bodies.put(p.source(), body);
        }
        return new Passage(id, p.source(), p.revision(), p.span(), body);
    }

    private List<String> inputs(List<UUID> ids) throws IOException {
        var bodies = new HashMap<String,String>();
        var text = new ArrayList<String>();
        for (var id : ids) text.add(resolve(id, bodies).text());
        return text;
    }

    private Map<UUID, Passage> snapshot() throws IOException {
        checkWorking(active.size(), sources.size(), textBytes, 16);
        if (!lazy) return active;
        var result = new HashMap<UUID, Passage>();
        var bodies = new HashMap<String,String>();
        for (var id : active.keySet()) result.put(id, resolve(id, bodies));
        return result;
    }

    private long textBytes;
    private final java.util.concurrent.locks.ReentrantReadWriteLock lifecycle =
            new java.util.concurrent.locks.ReentrantReadWriteLock(true);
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

    public Stats stats() {
        var lock = lifecycle.readLock();
        lock.lock();
        try {
            int deleted = (int) sources.values().stream().filter(s -> s.spans.isEmpty()).count();
            return new Stats(sources.size() - deleted, deleted, active.size(), pending, projectedBatches,
                    completedWrites, rollbacks);
        } finally {
            lock.unlock();
        }
    }
    private Bm25 lexical;

    private synchronized Bm25 lexicalIndex(Map<UUID, Passage> snapshot) {
        if (lexical == null) lexical = new Bm25(snapshot.values());
        return lexical;
    }

    /** Scope includes tenant, logical collection and backend deployment. Use one private directory per scope. */
    public static RagIndex open(Path directory, String scope, EmbeddingModel model, VectorStore.Factory factory)
            throws IOException, InterruptedException {
        return open(directory, scope, model, factory, Recovery.REPLAY);
    }

    public static RagIndex open(Path directory, String scope, EmbeddingModel model, VectorStore.Factory factory,
                                Recovery recovery) throws IOException, InterruptedException {
        return open(directory, scope, model, factory, recovery, Limits.unlimited());
    }

    public static RagIndex open(Path directory, String scope, EmbeddingModel model, VectorStore.Factory factory,
                                Recovery recovery, Limits limits) throws IOException, InterruptedException {
        return open(directory, scope, model, factory, recovery, limits, false);
    }

    public static RagIndex open(Path directory, String scope, EmbeddingModel model, VectorStore.Factory factory,
                                Recovery recovery, Limits limits, boolean lazy) throws IOException, InterruptedException {
        Objects.requireNonNull(limits);
        Objects.requireNonNull(recovery);
        if (scope.isBlank()) throw new IllegalArgumentException("scope required");
        Files.createDirectories(directory);
        var channel = FileChannel.open(directory.resolve("owner.lock"), CREATE, WRITE);
        try {
            if (channel.tryLock() == null) throw new IOException("catalog in use");
            return new RagIndex(directory, scope, model, factory, channel, recovery, limits, lazy);
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            try { channel.close(); } catch (IOException close) { e.addSuppressed(close); }
            throw e;
        }
    }

    private RagIndex(Path root, String scope, EmbeddingModel model, VectorStore.Factory factory, FileChannel owner,
                     Recovery recovery, Limits limits, boolean lazy)
            throws IOException, InterruptedException {
        this.limits = limits;
        this.lazy = lazy;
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
                checkCapacity(source);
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
        syncDirectory();
    }

    public String collection() { return physical; }

    public boolean put(String key, long revision, String text, ChunkStrategy strategy)
            throws IOException, InterruptedException {
        if (lifecycle.getReadHoldCount() != 0) throw new IllegalStateException("cannot write from a query callback");
        var lock = lifecycle.writeLock();
        lock.lockInterruptibly();
        try {
            ready();
            if (text.isBlank()) throw new IllegalArgumentException("use delete for empty sources");
            return change(new Source(key, revision, text, ChunkStrategy.checked(strategy, text)));
        } finally {
            lock.unlock();
        }
    }

    public boolean delete(String key, long revision) throws IOException, InterruptedException {
        if (lifecycle.getReadHoldCount() != 0) throw new IllegalStateException("cannot write from a query callback");
        var lock = lifecycle.writeLock();
        lock.lockInterruptibly();
        try {
            return change(new Source(key, revision, "", List.of()));
        } finally {
            lock.unlock();
        }
    }

    private void validate(Source source) throws IOException, InterruptedException {
        if (source.key.isBlank() || source.key.length() > 1024 || source.revision < 1
                || !UTF_8.newEncoder().canEncode(source.key) || !UTF_8.newEncoder().canEncode(source.text)) {
            throw new IllegalArgumentException("invalid source or revision");
        }
        ChunkStrategy.checked(_ -> source.spans, source.text);
        if (source.ids != null && (source.ids.size() != source.spans.size()
                || source.ids.stream().anyMatch(Objects::isNull) || new HashSet<>(source.ids).size() != source.ids.size()))
            throw new IOException("invalid vector identities");
    }

    private boolean change(Source source) throws IOException, InterruptedException {
        ready();
        validate(source);
        var old = load(sources.get(source.key));
        if (old != null && old.revision == source.revision && old.text.equals(source.text)
                && old.spans.equals(source.spans)) return false;
        if (old != null && source.revision <= old.revision) throw new IllegalArgumentException("conflicting revision");
        checkCapacity(source);
        if (old != null && !old.spans.isEmpty() && !source.spans.isEmpty()) {
            var prior = new HashMap<String, ArrayDeque<UUID>>();
            for (int i = 0; i < old.spans.size(); i++)
                prior.computeIfAbsent(old.spans.get(i).text(old.text), k -> new ArrayDeque<>()).add(id(old, i));
            var ids = new ArrayList<UUID>();
            for (int i = 0; i < source.spans.size(); i++) {
                var matches = prior.get(source.spans.get(i).text(source.text));
                ids.add(matches == null || matches.isEmpty() ? id(source, i) : matches.removeFirst());
            }
            source = new Source(source.key, source.revision, source.text, source.spans, List.copyOf(ids));
        }
        write(journal(), source);
        pending = true;
        recover();
        return true;
    }

    /** Replay is safe after a lost acknowledgment, a partial batch or a process restart. */
    public void recover() throws IOException, InterruptedException {
        if (lifecycle.getReadHoldCount() != 0) throw new IllegalStateException("cannot write from a query callback");
        var lock = lifecycle.writeLock();
        lock.lockInterruptibly();
        try {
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
            checkCapacity(next);
            project(next, identities(old));
            if (old != null) remove(old, identities(next));
            Files.move(journal(), path(next.key), ATOMIC_MOVE, REPLACE_EXISTING);
            syncDirectory();
            activate(next);
            pending = false;
            completedWrites++;
        } finally {
            lock.unlock();
        }
    }

    /** Persist the direction before compensation. A crash during rollback must never resume the failed update. */
    public void rollbackPending() throws IOException, InterruptedException {
        if (lifecycle.getReadHoldCount() != 0) throw new IllegalStateException("cannot write from a query callback");
        var lock = lifecycle.writeLock();
        lock.lockInterruptibly();
        try {
            if (!owner.isOpen()) throw new IllegalStateException("closed");
            if (!pending) return;
            if (!Files.exists(undo())) Files.move(journal(), undo(), ATOMIC_MOVE);
            syncDirectory();
            var rejected = read(undo(), Source.class);
            validate(rejected);
            var old = load(sources.get(rejected.key));
            if (old != null) {
                if (old.revision >= rejected.revision) throw new IOException("stale rollback");
                project(old, identities(rejected));
            }
            remove(rejected, identities(old));
            Files.delete(undo());
            syncDirectory();
            pending = false;
            rollbacks++;
        } finally {
            lock.unlock();
        }
    }

    private Set<UUID> identities(Source source) {
        if (source == null) return Set.of();
        var ids = new HashSet<UUID>();
        for (int i = 0; i < source.spans.size(); i++) ids.add(id(source, i));
        return ids;
    }

    private void remove(Source source, Set<UUID> retained) throws IOException, InterruptedException {
        for (int i = 0; i < source.spans.size();) {
            int count = Math.min(128, source.spans.size() - i);
            var batch = new ArrayList<UUID>(count);
            for (int j = 0; j < count; j++) batch.add(id(source, i++));
            batch.removeIf(retained::contains);
            if (!batch.isEmpty()) store.delete(List.copyOf(batch));
        }
    }

    public record Drift(int missing, int changed, int orphaned) {}

    /** Offline, exclusive and potentially billable. Re-embed all active passages, compare cosine directions. */
    public Drift verifyVectors(boolean repair) throws IOException, InterruptedException {
        if (lifecycle.getReadHoldCount() != 0) throw new IllegalStateException("query callback");
        var lock = lifecycle.writeLock();
        lock.lockInterruptibly();
        try {
            ready();
            if (!(store instanceof VectorStore.Auditable remote)) throw new UnsupportedOperationException("no scan");
            var missing = new HashSet<>(active.keySet());
            var changed = new ArrayList<UUID>();
            var extra = new HashSet<UUID>();
            int size = Math.min(64, model.batchSize());
            remote.scan(batch -> {
                for (int from = 0; from < batch.size(); from += size) {
                    var known = new ArrayList<VectorStore.Point>();
                    for (var point : batch.subList(from, Math.min(from + size, batch.size()))) {
                        if (missing.remove(point.id())) known.add(point);
                        else if (active.containsKey(point.id()) || !extra.add(point.id()))
                            throw new IOException("Duplicate vector ID");
                    }
                    if (known.isEmpty()) continue;
                    var expected = model.embed(inputs(known.stream().map(VectorStore.Point::id).toList()));
                    for (int i = 0; i < known.size(); i++) {
                        var point = known.get(i);
                        try {
                            if (EmbeddingModel.cosine(expected.get(i), point.vector()) < 0.99999) changed.add(point.id());
                        } catch (IllegalArgumentException invalid) { changed.add(point.id()); }
                    }
                }
            });
            var result = new Drift(missing.size(), changed.size(), extra.size());
            if (repair && !result.equals(new Drift(0, 0, 0))) {
                changed.addAll(missing);
                for (int from = 0; from < changed.size(); from += size) {
                    var ids = changed.subList(from, Math.min(changed.size(), from + size));
                    var vectors = model.embed(inputs(ids));
                    var points = new ArrayList<VectorStore.Point>();
                    for (int i = 0; i < ids.size(); i++) points.add(new VectorStore.Point(ids.get(i), vectors.get(i)));
                    store.upsert(points);
                }
                var orphans = List.copyOf(extra);
                for (int from = 0; from < orphans.size(); from += size)
                    store.delete(orphans.subList(from, Math.min(orphans.size(), from + size)));
                if (!verifyVectors(false).equals(new Drift(0, 0, 0))) throw new IOException("Repair not confirmed");
            }
            return result;
        } finally { lock.unlock(); }
    }

    public record Audit(long checked, long missing, long repaired) {}

    /** Checks presence only. No embedding or writes in preview mode. Recheck after each repair batch. */
    public Audit reconcile(boolean repair) throws IOException, InterruptedException {
        if (lifecycle.getReadHoldCount() != 0) throw new IllegalStateException("cannot write from a query callback");
        var lock = lifecycle.writeLock();
        lock.lockInterruptibly();
        try {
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
                        inputs.add(source.spans.get(from + i).text(load(source).text));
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
        } finally {
            lock.unlock();
        }
    }

    public void rebuild() throws IOException, InterruptedException {
        if (lifecycle.getReadHoldCount() != 0) throw new IllegalStateException("cannot write from a query callback");
        var lock = lifecycle.writeLock();
        lock.lockInterruptibly();
        try {
            ready();
            for (var source : sources.values()) project(load(source));
        } finally {
            lock.unlock();
        }
    }

    private void project(Source source) throws IOException, InterruptedException {
        project(source, Set.of());
    }

    private void project(Source source, Set<UUID> retained) throws IOException, InterruptedException {
        int size = Math.min(64, model.batchSize());
        for (int i = 0; i < source.spans.size(); i += size) {
            var keys = new ArrayList<UUID>();
            var inputs = new ArrayList<String>();
            for (int k = i; k < Math.min(i + size, source.spans.size()); k++) {
                UUID key = id(source, k);
                if (retained.contains(key)) continue;
                keys.add(key);
                inputs.add(source.spans.get(k).text(source.text));
            }
            if (keys.isEmpty()) continue;
            var vectors = model.embed(inputs);
            List<VectorStore.Point> points = new ArrayList<>();
            for (int j = 0; j < vectors.size(); j++) {
                points.add(new VectorStore.Point(keys.get(j), vectors.get(j)));
            }
            store.upsert(List.copyOf(points));
            projectedBatches++;
        }
    }

    private long updatedBytes(Source source, Source old) {
        return textBytes + source.text.getBytes(UTF_8).length - (old == null ? 0 : lengths.get(old.key));
    }

    /** Planning bound including retained metadata, temporary text and candidate bookkeeping. */
    private void checkWorking(long count, long documents, long bytes, long multiplier) throws IOException {
        if (limits.maxWorkingBytes == Long.MAX_VALUE) return;
        long available = limits.maxWorkingBytes - count * 512 - documents * 384;
        if (available < 0 || bytes > available / multiplier) throw new IOException("catalog working budget exceeded");
    }

    private void checkCapacity(Source source) throws IOException {
        var old = sources.get(source.key);
        long count = (long) active.size() + source.spans.size() - (old == null ? 0 : old.spans.size());
        checkWorking(count, sources.size() + (old == null ? 1L : 0L),
                lazy ? source.text.getBytes(UTF_8).length : updatedBytes(source, old), 4);
        if (count > limits.maxPassages || updatedBytes(source, old) > limits.maxTextBytes)
            throw new IOException("catalog capacity exceeded");
    }

    private void activate(Source source) {
        textBytes = updatedBytes(source, sources.get(source.key));
        lexical = null;
        lengths.put(source.key, source.text.getBytes(UTF_8).length);
        if (lazy) {
            digests.put(source.key, digest(source.text));
            source = new Source(source.key, source.revision, null, source.spans, source.ids);
        }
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
        if (source.ids != null) return source.ids.get(ordinal);
        var bytes = HexFormat.of().parseHex(digest(physical, source.key, Long.toString(source.revision),
                Integer.toString(ordinal)));
        var buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    @Override public List<Retrieval.Hit> search(String query, int limit) throws IOException, InterruptedException {
        return nearest(query, limit).stream()
                .map(hit -> new Retrieval.Hit(hit.passage(), Math.clamp((hit.score() + 1) / 2, 0, 1))).toList();
    }

    public List<Result> nearest(String query, int limit) throws IOException, InterruptedException {
        var lock = lifecycle.readLock();
        lock.lockInterruptibly();
        try {
            ready();
            if (limit < 1 || limit > 1000 || query.isBlank() || query.length() > 8192) throw new IllegalArgumentException("invalid search");
            if (active.isEmpty()) return List.of();
            var vector = model.embed(List.of(query)).getFirst();
            var seen = new HashSet<UUID>();
            var bodies = new HashMap<String,String>();
            var results = new ArrayList<Result>();
            for (var match : store.search(vector, limit)) {
                if (active.containsKey(match.id()) && seen.add(match.id()))
                    results.add(new Result(resolve(match.id(), bodies), match.similarity()));
                if (results.size() == limit) break;
            }
            return List.copyOf(results);
        } finally {
            lock.unlock();
        }
    }

    public List<Retrieval.Hit> search(String query, int limit, int window, double vectorWeight,
                                                 double lexicalWeight, List<Retrieval.Lane> extra,
                                                 Retrieval.Reranker reranker) throws IOException, InterruptedException {
        var lock = lifecycle.readLock();
        lock.lockInterruptibly();
        try {
            ready();
            if (!(vectorWeight >= 0 && lexicalWeight >= 0)) throw new IllegalArgumentException("negative weight");
            var lanes = new ArrayList<Retrieval.Lane>();
            if (vectorWeight > 0) lanes.add(new Retrieval.Lane(vectorWeight, (q, k) -> active.isEmpty()
                    ? List.of() : store.search(model.embed(List.of(q)).getFirst(), k)));
            var snapshot = snapshot();
            if (lexicalWeight > 0) {
                lanes.add(new Retrieval.Lane(lexicalWeight, lexicalIndex(snapshot)));
            }
            lanes.addAll(extra);
            return Retrieval.fuse(query, limit, window, snapshot, lanes, reranker);
        } finally {
            lock.unlock();
        }
    }

    public List<dev.docindex.rag.SearchPlan.Result> search(dev.docindex.rag.SearchPlan plan,
            java.util.function.Predicate<Passage> filter, String query, List<String> expansions,
            java.util.function.Function<List<Passage>, List<Retrieval.Lane>> lanes, Retrieval.Reranker reranker)
            throws IOException, InterruptedException {
        var lock = lifecycle.readLock();
        lock.lockInterruptibly();
        try {
            ready();
            return plan.search(snapshot().values(), filter, query, expansions, lanes, reranker);
        } finally { lock.unlock(); }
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

    private void syncDirectory() throws IOException {
        if (java.io.File.separatorChar == '\\' && root.getFileSystem() == java.nio.file.FileSystems.getDefault()) {
            WindowsDirectory.flush(root);
            return;
        }
        if (!root.getFileSystem().supportedFileAttributeViews().contains("posix"))
            throw new IOException("Directory synchronization unavailable");
        try (var directory = FileChannel.open(root, READ)) {
            directory.force(true);
        }
    }

    private void write(Path file, Object value) throws IOException {
        // Never commit input that this version's JSON reader cannot replay.
        if (value instanceof Source source && source.text.length() > 16_000_000) {
            throw new IOException("source too large for a single local snapshot");
        }
        var stage = root.resolve("stage.tmp");
        try (var channel = FileChannel.open(stage, CREATE, TRUNCATE_EXISTING, WRITE)) {
            try (var json = AdapterJson.JSON.createGenerator(java.nio.channels.Channels.newOutputStream(channel))) {
                json.disable(com.fasterxml.jackson.core.JsonGenerator.Feature.AUTO_CLOSE_TARGET);
                AdapterJson.JSON.writeValue(json, value);
            }
            channel.force(true);
        }
        Files.move(stage, file, ATOMIC_MOVE, REPLACE_EXISTING);
        if (file.equals(journal())) pending = true;
        syncDirectory();
    }

    @Override public void close() throws IOException {
        if (lifecycle.getReadHoldCount() != 0) throw new IllegalStateException("cannot write from a query callback");
        var lock = lifecycle.writeLock();
        lock.lock();
        try {
            owner.close();
        } finally {
            lock.unlock();
        }
    }
}
