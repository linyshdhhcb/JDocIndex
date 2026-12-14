package dev.docindex.rag.adapters;

import java.io.IOException;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.*;

/** Win32 directory handles require FILE_FLAG_BACKUP_SEMANTICS. */
final class WindowsDirectory {
    private WindowsDirectory() {}

    private static final class Api {
        static final SymbolLookup KERNEL = SymbolLookup.libraryLookup("kernel32.dll", Arena.global());
        static final MethodHandle OPEN = bind("CreateFileW", ADDRESS, ADDRESS, JAVA_INT, JAVA_INT,
                ADDRESS, JAVA_INT, JAVA_INT, ADDRESS);
        static final MethodHandle FLUSH = bind("FlushFileBuffers", JAVA_INT, ADDRESS);
        static final MethodHandle CLOSE = bind("CloseHandle", JAVA_INT, ADDRESS);

        private static MethodHandle bind(String name, MemoryLayout result, MemoryLayout... args) {
            return Linker.nativeLinker().downcallHandle(KERNEL.find(name).orElseThrow(),
                    FunctionDescriptor.of(result, args));
        }
    }

    static void flush(Path root) throws IOException {
        try (var arena = Arena.ofConfined()) {
            var path = arena.allocateFrom(root.toAbsolutePath().toString(), StandardCharsets.UTF_16LE);
            var handle = (MemorySegment) Api.OPEN.invokeExact(path, 0x40000000, 7, MemorySegment.NULL,
                    3, 0x02000000, MemorySegment.NULL);
            if (handle.address() == -1L) throw new IOException("Cannot open directory for synchronization");
            try {
                if ((int) Api.FLUSH.invokeExact(handle) == 0) throw new IOException("Directory flush failed");
            } finally {
                if ((int) Api.CLOSE.invokeExact(handle) == 0) throw new IOException("Directory close failed");
            }
        } catch (IOException e) {
            throw e;
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError fatal) throw fatal;
            throw new IOException("Win32 directory sync requires native access for docindex.rag.adapters", e);
        }
    }
}
