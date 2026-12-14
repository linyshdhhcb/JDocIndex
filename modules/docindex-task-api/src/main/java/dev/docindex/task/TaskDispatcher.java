package dev.docindex.task;

import java.io.IOException;

/** A started consumer. Dispatch acknowledges work only after a durable commit. */
public interface TaskDispatcher extends AutoCloseable {
    @FunctionalInterface
    interface Factory {
        TaskDispatcher start(int parallelism) throws IOException;
    }

    default int dispatchThreads() { return 1; }
    boolean dispatch() throws IOException, InterruptedException;
    @Override void close() throws IOException;
}
