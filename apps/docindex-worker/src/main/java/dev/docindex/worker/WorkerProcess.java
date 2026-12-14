package dev.docindex.worker;

import dev.docindex.app.JDocIndex;

/** Blocking service lifecycle. The host owns the worker and closes it on return. */
public final class WorkerProcess {
    private WorkerProcess() {}

    public static void run(JDocIndex.WorkerRuntime worker) throws java.io.IOException, InterruptedException {
        worker.start();
        var shutdown = new Thread(worker::close, "docindex-worker-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            System.err.println("JDocIndex worker started");
            worker.awaitTermination();
            var status = worker.shutdownStatus();
            if (!status.clean()) throw new java.io.IOException("Incomplete worker shutdown " + status);
        } finally {
            try { Runtime.getRuntime().removeShutdownHook(shutdown); }
            catch (IllegalStateException stopping) { /* JVM shutdown owns the hook. */ }
        }
    }
}
