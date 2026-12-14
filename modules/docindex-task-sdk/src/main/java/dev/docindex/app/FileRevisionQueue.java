package dev.docindex.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.rag.ChunkStrategy;
import dev.docindex.rag.RevisionStore;
import dev.docindex.task.TaskDispatcher;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.file.StandardOpenOption.*;

/**
 * A single-owner spool for a trusted collection. Keep the same store and chunking
 * configuration across restarts. Callers own the store and close the worker first.
 */
public final class FileRevisionQueue implements TaskDispatcher.Factory, AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private record Change(String key, long revision, String text) {}
    private final Path root;
    private final FileChannel owner;
    private final RevisionStore store;
    private final ChunkStrategy strategy;
    private final AtomicBoolean running = new AtomicBoolean();

    public FileRevisionQueue(Path directory, RevisionStore store, ChunkStrategy strategy) throws IOException {
        this.store = Objects.requireNonNull(store);
        this.strategy = Objects.requireNonNull(strategy);
        root = Files.createDirectories(directory).toRealPath();
        owner = FileChannel.open(root.resolve(".owner"), CREATE, WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            if (owner.tryLock() == null) throw new IOException("Queue in use");
        } catch (RuntimeException | IOException e) {
            owner.close();
            throw e;
        }
    }

    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    public void put(String key, long revision, String text) throws IOException {
        if (text.isBlank() || text.length() > MAX_BYTES) throw new IllegalArgumentException("Invalid text");
        submit(new Change(key, revision, text));
    }

    public void delete(String key, long revision) throws IOException {
        submit(new Change(key, revision, null));
    }

    private synchronized void submit(Change change) throws IOException {
        if (!owner.isOpen()) throw new IOException("Queue closed");
        if (change.key.isBlank() || change.key.length() > 1024 || change.revision < 1)
            throw new IllegalArgumentException("Invalid revision");
        byte[] bytes = JSON.writeValueAsBytes(change);
        if (bytes.length > MAX_BYTES) throw new IOException("Revision exceeds queue limit");
        String id = hash(change.key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var target = root.resolve(id + "-" + hash(bytes) + ".job");
        try (var entries = Files.newDirectoryStream(root, id + "-*.job")) {
            for (var existing : entries) {
                if (!existing.equals(target)) throw new IOException("Source has a pending revision");
                read(existing);
                return;
            }
        }
        var tmp = Files.createTempFile(root, ".pending-", ".part");
        try {
            try (var channel = FileChannel.open(tmp, WRITE, LinkOption.NOFOLLOW_LINKS)) {
                var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(tmp); }
    }

    private static Change read(Path job) throws IOException {
        if (!Files.isRegularFile(job, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid queue entry");
        try (var input = Files.newInputStream(job, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES || !job.getFileName().toString().endsWith("-" + hash(bytes) + ".job"))
                throw new IOException("Corrupt queue entry");
            var change = JSON.readValue(bytes, Change.class);
            String id = hash(change.key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (!job.getFileName().toString().startsWith(id + "-")) throw new IOException("Wrong source");
            return change;
        }
    }

    @Override public synchronized TaskDispatcher start(int parallelism) throws IOException {
        if (!owner.isOpen() || !running.compareAndSet(false, true)) throw new IOException("Queue unavailable");
        return new TaskDispatcher() {
            private boolean closed;

            private boolean active;

            @Override public boolean dispatch() throws IOException, InterruptedException {
                synchronized (this) {
                    if (closed || active) throw new IOException("Dispatcher unavailable");
                    active = true;
                }
                try { return next(); }
                finally {
                    synchronized (this) {
                        active = false;
                        if (closed) running.set(false);
                    }
                }
            }

            private boolean next() throws IOException, InterruptedException {
                Path job;
                try (var pending = Files.newDirectoryStream(root, "*.job")) {
                    var files = pending.iterator();
                    if (!files.hasNext()) return false;
                    job = files.next();
                }
                var change = read(job);
                if (change.text == null) store.delete(change.key, change.revision);
                else store.put(change.key, change.revision, change.text, strategy);
                synchronized (FileRevisionQueue.this) { Files.delete(job); }
                return true;
            }

            @Override public synchronized void close() {
                if (!closed && !active) running.set(false);
                closed = true;
            }
        };
    }

    @Override public synchronized void close() throws IOException {
        if (running.get()) throw new IOException("Close the worker before the queue");
        owner.close();
    }
}
