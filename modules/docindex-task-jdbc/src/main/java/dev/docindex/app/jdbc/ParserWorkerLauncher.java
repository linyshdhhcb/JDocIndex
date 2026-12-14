package dev.docindex.app.jdbc;

import java.util.List;

/** Adapts the parser JVM entry point for application archives with a custom class loader. */
public interface ParserWorkerLauncher {
    /** Return JVM options and a main class, or an empty list if this launcher does not apply. */
    List<String> launch(String mainClass);
}
