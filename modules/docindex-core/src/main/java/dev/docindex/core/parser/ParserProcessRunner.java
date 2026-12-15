package dev.docindex.core.parser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/** Runs an application-configured parser command in a caller-owned attempt directory. */
public final class ParserProcessRunner {
    /** Marker in the first JVM option slot. The parent owns the directory until child exit. */
    public static final String PRIVATE_JAVA_TMP = "-Djava.io.tmpdir={private-worker-directory}";

    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(40);
    private static final long STOP_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long DESCENDANT_GRACE_NANOS = TimeUnit.MILLISECONDS.toNanos(250);

    /** Drains both output channels, retaining at most {@code maxLogBytes} bytes from each. */
    public Result run(List<String> command, Path attemptDirectory, Duration timeout, int maxLogBytes)
            throws IOException, InterruptedException {
        var args = List.copyOf(command);
        if (args.size() < 2 || !PRIVATE_JAVA_TMP.equals(args.get(1))) {
            return launch(args, attemptDirectory, timeout, maxLogBytes);
        }
        // A loaded DLL cannot be deleted in a Windows shutdown hook of the loading JVM.
        Path temporary;
        try {
            temporary = Files.createTempDirectory("jdocindex-worker-").toAbsolutePath();
        } catch (IOException failure) {
            throw new IOException("NATIVE_LOAD_FAILED: cannot create the parser temporary directory", failure);
        }
        try (var cleanup = (java.io.Closeable) () -> removeTemporaryTree(temporary)) {
            var isolated = new java.util.ArrayList<>(args);
            isolated.set(1, "-Djava.io.tmpdir=" + temporary);
            return launch(isolated, attemptDirectory, timeout, maxLogBytes);
        }
    }

    private static void removeTemporaryTree(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private Result launch(List<String> command, Path attemptDirectory, Duration timeout, int maxLogBytes)
            throws IOException, InterruptedException {
        long timeoutNanos = Objects.requireNonNull(timeout, "timeout").toNanos();
        if (timeoutNanos <= 0 || maxLogBytes < 0) {
            throw new IllegalArgumentException("A positive timeout and nonnegative log byte limit are required");
        }
        if (Thread.interrupted()) {
            throw new InterruptedException("Parser launch cancelled");
        }

        long deadline = System.nanoTime() + timeoutNanos;
        var builder = new ProcessBuilder(List.copyOf(command)).directory(attemptDirectory.toFile());
        if (command.size() > 2 && "-I".equals(command.get(1)) && "-B".equals(command.get(2))) {
            var allowed = Set.of("PATH", "SYSTEMROOT", "WINDIR", "HOME", "USERPROFILE", "TEMP", "TMP",
                    "TMPDIR", "LANG", "LC_ALL", "APPDATA", "LOCALAPPDATA", "LD_LIBRARY_PATH",
                    "HF_HOME", "DOCINDEX_PADDLE_MODELS", "OMP_NUM_THREADS", "MKL_NUM_THREADS", "MINERU_DEVICE_MODE", "MINERU_TOOLS_CONFIG_JSON", "CUDA_VISIBLE_DEVICES");
            builder.environment().keySet().removeIf(k -> !allowed.contains(k.toUpperCase(java.util.Locale.ROOT)));
        }
        Process process = builder.start();
        Set<ProcessHandle> descendants = new HashSet<>();

        try (var stdin = process.getOutputStream();
             var stdout = process.getInputStream();
             var stderr = process.getErrorStream()) {
            var out = new FutureTask<>(() -> drain(stdout, maxLogBytes));
            var err = new FutureTask<>(() -> drain(stderr, maxLogBytes));
            try {
                Thread.startVirtualThread(out);
                Thread.startVirtualThread(err);
                stdin.close();
                awaitExit(process, descendants, deadline, timeout);
                awaitDescendants(descendants, deadline, timeout);
                return new Result(process.exitValue(), log(out, deadline, timeout), log(err, deadline, timeout));
            } catch (IOException | InterruptedException | RuntimeException failure) {
                try {
                    terminate(process, descendants);
                } catch (IOException | RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                } finally {
                    out.cancel(true);
                    err.cancel(true);
                }
                throw failure;
            }
        }
    }

    private static void awaitExit(Process process, Set<ProcessHandle> descendants, long deadline, Duration timeout)
            throws InterruptedException, ParserTimeoutException {
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            process.descendants().forEach(descendants::add);
            if (process.waitFor(Math.min(remaining, POLL_NANOS), TimeUnit.NANOSECONDS)) {
                return;
            }
        }
        throw new ParserTimeoutException(timeout);
    }

    private static void awaitDescendants(Set<ProcessHandle> descendants, long deadline, Duration timeout)
            throws IOException, InterruptedException {
        long grace = System.nanoTime() + DESCENDANT_GRACE_NANOS;
        boolean onlyConsoleHosts = false;
        while (descendants.stream().anyMatch(ProcessHandle::isAlive)) {
            long now = System.nanoTime();
            if (deadline - now <= 0) throw new ParserTimeoutException(timeout);
            if (!onlyConsoleHosts && grace - now <= 0) {
                // Windows may still be closing the worker's hidden console after the
                // worker has exited. Wait for the OS host, never for an arbitrary helper.
                for (var child : descendants) {
                    if (!isSystemConsoleHost(child) && child.isAlive()) {
                        throw new IOException("Parser process exited with a running descendant");
                    }
                }
                onlyConsoleHosts = true;
                continue;
            }
            long remaining = onlyConsoleHosts ? deadline - now : Math.min(deadline - now, grace - now);
            TimeUnit.NANOSECONDS.sleep(Math.min(remaining, POLL_NANOS));
        }
    }

    private static boolean isSystemConsoleHost(ProcessHandle child) {
        if (!System.getProperty("os.name").startsWith("Windows")) return false;
        String root = System.getenv("SystemRoot");
        if (root == null || root.isBlank()) return false;
        Path host = Path.of(root, "System32", "conhost.exe");
        return child.info().command().map(Path::of).filter(host::equals).isPresent();
    }

    private static Log drain(InputStream stream, int maxBytes) throws IOException {
        byte[] buffer = new byte[8192];
        var captured = new ByteArrayOutputStream(Math.min(maxBytes, buffer.length));
        boolean truncated = false;
        int count;
        while ((count = stream.read(buffer)) != -1) {
            int keep = Math.min(count, maxBytes - captured.size());
            captured.write(buffer, 0, keep);
            truncated |= keep < count;
        }
        return new Log(captured.toString(StandardCharsets.UTF_8), truncated);
    }

    private static Log log(FutureTask<Log> capture, long deadline, Duration timeout)
            throws IOException, InterruptedException {
        try {
            return capture.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException failure) {
            throw new ParserTimeoutException(timeout);
        } catch (ExecutionException failure) {
            throw new IOException("Could not read parser diagnostics", failure.getCause());
        }
    }

    private static void terminate(Process process, Set<ProcessHandle> descendants) throws IOException {
        long started = System.nanoTime();
        process.descendants().forEach(descendants::add);
        descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        // Give the parser a brief chance to reap its children before terminating it.
        awaitStopped(() -> descendants.stream().anyMatch(ProcessHandle::isAlive),
                started + DESCENDANT_GRACE_NANOS);

        process.descendants().forEach(descendants::add);
        process.destroyForcibly();
        descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        if (!awaitStopped(() -> process.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive),
                started + STOP_TIMEOUT_NANOS)) {
            throw new IOException("Parser process tree did not terminate within the cleanup deadline");
        }
    }

    private static boolean awaitStopped(BooleanSupplier stillRunning, long deadline) {
        boolean interrupted = Thread.interrupted();
        try {
            while (stillRunning.getAsBoolean()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                LockSupport.parkNanos(Math.min(remaining, POLL_NANOS));
                interrupted |= Thread.interrupted();
            }
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public record Result(int exitCode, Log stdout, Log stderr) {
    }

    public record Log(String text, boolean truncated) {
    }
}
