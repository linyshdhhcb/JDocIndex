package dev.docindex.core.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class ParserProcessRunnerTest {
    private static final Duration NORMAL_TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path attempt;

    private final ParserProcessRunner runner = new ParserProcessRunner();

    @Test
    void cleansNativeExtractionAfterWorkerExit() throws Exception {
        for (int code : List.of(0, 17)) {
            var command = javaCommand("native", Integer.toString(code));
            command.add(1, ParserProcessRunner.PRIVATE_JAVA_TMP);
            var result = runner.run(command, attempt, NORMAL_TIMEOUT, 1024);
            assertEquals(code, result.exitCode());
            var path = Path.of(Files.readString(attempt.resolve("private-temp.txt")));
            assertTrue(path.getFileName().toString().startsWith("jdocindex-worker-"));
            assertFalse(Files.exists(path));
        }
    }

    @Test
    void passesArgumentsAndUsesTheAttemptDirectory() throws Exception {
        String argument = "中文 文档 & 文件.docx";
        // A legacy Windows java.exe launcher narrows argv to the active ANSI code page.
        // Exercise CreateProcessW with a Unicode-aware child on those hosts.
        var command = javaCommand("argument", argument);
        if (System.getProperty("os.name").startsWith("Windows")) {
            Path fixture = Files.writeString(attempt.resolve("child.ps1"), """
                    param([string]$value)
                    $bytes = [Text.Encoding]::UTF8.GetBytes($value)
                    [IO.File]::WriteAllBytes('argument.txt', $bytes)
                    [Console]::OpenStandardOutput().Write($bytes, 0, $bytes.Length)
                    [Console]::Error.Write('diagnostic')
                    """);
            command = List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-File",
                    fixture.toString(), argument);
        }
        var result = runner.run(command, attempt, NORMAL_TIMEOUT, 1024);

        assertEquals(0, result.exitCode());
        assertEquals(argument, Files.readString(attempt.resolve("argument.txt")));
        assertEquals(argument, result.stdout().text());
        assertFalse(result.stdout().truncated());
        assertEquals("diagnostic", diagnostic(result.stderr().text()));
    }

    @Test
    void drainsBothPipesWithoutRetainingBytesBeyondTheLimit() throws Exception {
        int limit = 1024;
        var result = runner.run(javaCommand("noisy"), attempt, NORMAL_TIMEOUT, limit);

        assertEquals(0, result.exitCode());
        assertEquals("o".repeat(limit), result.stdout().text());
        assertEquals(limit, result.stderr().text().getBytes(StandardCharsets.UTF_8).length);
        String payload = diagnostic(result.stderr().text());
        assertFalse(payload.isEmpty());
        assertEquals("e".repeat(payload.length()), payload);
        assertTrue(result.stdout().truncated());
        assertTrue(result.stderr().truncated());
    }

    @Test
    void preservesNonzeroExitAndDiagnostic() throws Exception {
        var result = runner.run(javaCommand("fail"), attempt, NORMAL_TIMEOUT, 512);

        assertEquals(17, result.exitCode());
        assertEquals("parser failed", diagnostic(result.stderr().text()));
        assertFalse(result.stderr().truncated());
    }

    @Test
    void stopsTimedOutParserAndItsDescendant() throws Exception {
        assertThrows(ParserTimeoutException.class,
                () -> runner.run(javaCommand("hold-tree"), attempt, Duration.ofSeconds(4), 100));

        assertStopped(readPid("root.pid"));
        assertStopped(readPid("child.pid"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void waitsForWindowsConsoleHostBeyondOrdinaryChildGrace() throws Exception {
        Process peer = consolePeer(900);
        try {
            var result = runner.run(javaCommand("console-worker"), attempt, NORMAL_TIMEOUT, 1024);
            assertEquals(0, result.exitCode(), result.stderr().text());
            assertTrue(Files.exists(attempt.resolve("released")));
            assertTrue(peer.waitFor(3, TimeUnit.SECONDS));
            assertEquals(0, peer.exitValue());
        } finally {
            if (peer.isAlive()) peer.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void consoleHostCannotExtendParserDeadline() throws Exception {
        Process peer = consolePeer(10_000);
        try {
            assertThrows(ParserTimeoutException.class,
                    () -> runner.run(javaCommand("console-worker"), attempt, Duration.ofSeconds(4), 1024));
            assertTrue(Files.exists(attempt.resolve("worker-exited")));
            assertFalse(Files.exists(attempt.resolve("released")));
        } finally {
            if (peer.isAlive()) peer.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
        }
    }

    private Process consolePeer(int holdMillis) throws Exception {
        // A sibling holds the worker's private console open after the worker exits.
        // Only the OS console host, not the sibling, belongs to the worker tree.
        var command = javaCommand("console-peer", Integer.toString(holdMillis));
        command.add(1, "--enable-native-access=ALL-UNNAMED");
        return new ProcessBuilder(command).directory(attempt.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
    }

    @Test
    void rejectsAnExitThatLeavesAChildRunning() throws Exception {
        var failure = assertThrows(IOException.class,
                () -> runner.run(javaCommand("leave-descendant"), attempt, NORMAL_TIMEOUT, 100));

        assertEquals("Parser process exited with a running descendant", failure.getMessage());
        assertStopped(readPid("child.pid"));
        // Process termination may precede Windows releasing the current directory handle.
        Files.delete(attempt.resolve("child.pid"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (true) {
            try {
                Files.delete(attempt);
                break;
            } catch (java.nio.file.FileSystemException busy) {
                if (System.nanoTime() >= deadline) throw busy;
                Thread.sleep(25);
            }
        }
    }

    @Test
    void stopsParserWhenTheCallerIsInterrupted() throws Exception {
        var task = new FutureTask<>(() -> runner.run(javaCommand("hold"), attempt, NORMAL_TIMEOUT, 100));
        Thread caller = Thread.ofPlatform().daemon().start(task);
        long pid;
        try {
            pid = awaitPid();
        } finally {
            caller.interrupt();
        }

        var failure = assertThrows(ExecutionException.class, () -> task.get(6, TimeUnit.SECONDS));
        assertInstanceOf(InterruptedException.class, failure.getCause());
        assertStopped(pid);
    }

    // The JVM itself writes an options banner before the fixture runs, including on managed build hosts.
    static String diagnostic(String stderr) {
        return stderr.replaceFirst("\\A(?:(?:NOTE: )?Picked up (?:JAVA_TOOL_OPTIONS|_JAVA_OPTIONS|JDK_JAVA_OPTIONS): [^\\r\\n]*\\R)+", "");
    }

    private long awaitPid() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        Path marker = attempt.resolve("root.pid");
        while (System.nanoTime() < deadline) {
            if (Files.exists(marker) && !Files.readString(marker).isBlank()) {
                return readPid("root.pid");
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Parser fixture did not start");
    }

    private long readPid(String marker) throws IOException {
        return Long.parseLong(Files.readString(attempt.resolve(marker)).strip());
    }

    private static void assertStopped(long pid) {
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false),
                () -> "Parser fixture still alive: " + pid);
    }

    private static List<String> javaCommand(String... arguments) throws Exception {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.exists(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        Path classPath = Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var command = new ArrayList<>(List.of(java.toString(), "-cp", classPath.toString(), Child.class.getName()));
        command.addAll(List.of(arguments));
        return command;
    }

    public static final class Child {
        private static void awaitFile(String name) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            Path marker = Path.of(name);
            while (!Files.exists(marker) || Files.size(marker) == 0) {
                if (System.nanoTime() >= deadline) throw new IOException("Missing " + name);
                Thread.sleep(20);
            }
        }

        public static void main(String[] args) throws Throwable {
            switch (args[0]) {
                case "console-worker" -> {
                    Files.writeString(Path.of("worker.pid"), Long.toString(ProcessHandle.current().pid()));
                    awaitFile("attached");
                    Thread.sleep(400); // let the runner observe the real conhost.exe
                }
                case "console-peer" -> {
                    awaitFile("worker.pid");
                    int pid = Integer.parseInt(Files.readString(Path.of("worker.pid")));
                    var worker = ProcessHandle.of(pid).orElseThrow();
                    var kernel = SymbolLookup.libraryLookup("kernel32.dll", Arena.global());
                    var linker = Linker.nativeLinker();
                    linker.downcallHandle(kernel.find("FreeConsole").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT)).invoke();
                    var attach = linker.downcallHandle(kernel.find("AttachConsole").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT));
                    if ((int) attach.invokeExact(pid) == 0) throw new IOException("AttachConsole failed");
                    Files.writeString(Path.of("attached"), "ready");
                    worker.onExit().get(5, TimeUnit.SECONDS);
                    Files.createFile(Path.of("worker-exited"));
                    Thread.sleep(Integer.parseInt(args[1]));
                    Files.createFile(Path.of("released"));
                }
                case "native" -> {
                    Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
                    Files.writeString(Files.createDirectory(tmp.resolve("nested")).resolve("test.dll"), "stub");
                    Files.writeString(Path.of("private-temp.txt"), tmp.toString());
                    System.exit(Integer.parseInt(args[1]));
                }
                case "argument" -> {
                    Files.writeString(Path.of("argument.txt"), args[1]);
                    System.out.writeBytes(args[1].getBytes(StandardCharsets.UTF_8));
                    System.err.print("diagnostic");
                }
                case "noisy" -> {
                    System.out.print("o".repeat(262_144));
                    System.err.print("e".repeat(262_144));
                }
                case "fail" -> {
                    System.err.print("parser failed");
                    System.exit(17);
                }
                case "hold-tree", "leave-descendant" -> {
                    Process descendant = new ProcessBuilder(javaCommand("sleep")).start();
                    Files.writeString(Path.of("child.pid"), Long.toString(descendant.pid()));
                    if (args[0].equals("hold-tree")) {
                        hold();
                    } else {
                        Thread.sleep(Duration.ofMillis(750));
                    }
                }
                case "hold" -> hold();
                case "sleep" -> Thread.sleep(Duration.ofMinutes(1));
                default -> throw new IllegalArgumentException(args[0]);
            }
        }

        private static void hold() throws Exception {
            Files.writeString(Path.of("root.pid"), Long.toString(ProcessHandle.current().pid()));
            Thread.sleep(Duration.ofMinutes(1));
        }
    }
}
