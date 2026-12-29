package dev.docindex.app.jdbc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Trusted deployment settings. The revision identifies pinned models and Python dependencies. */
public record PythonParser(String backend, Path python, Path script, String revision, String digest) {
    private static final Set<String> BACKENDS = Set.of("bundle", "pdf-tables", "pdf-recover", "docling", "paddleocr", "paddleocr-photo", "paddleocr-diagram", "mineru", "mineru-text");

    private static boolean supported(String name) {
        return BACKENDS.contains(name) || name.equals("pdf-layout") || name.equals("pdf-layout-dual")
                || name.matches("custom-[a-z][a-z0-9-]{0,30}");
    }

    public PythonParser {
        if (!supported(backend) || !python.isAbsolute() || !script.isAbsolute()
                || !revision.matches("[a-zA-Z0-9._-]{1,64}") || !digest.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Invalid parser name, absolute paths, revision or script digest");
        }
    }

    public static PythonParser load(String backend, Path python, Path script, String revision) throws IOException {
        if (!Files.isRegularFile(python) || !Files.isExecutable(python)
                || !Files.isRegularFile(script) || Files.size(script) > 1_048_576) {
            throw new IOException("Expected Python executable and parser script");
        }
        try {
            var hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(script));
            return new PythonParser(backend, python, script, revision, HexFormat.of().formatHex(hash));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static PythonParser configured(Map<String, String> env) throws IOException {
        String name = env.getOrDefault("DOCINDEX_PARSER", "xberg");
        if ("xberg".equals(name)) return null;
        if (!supported(name)) {
            throw new IllegalArgumentException("DOCINDEX_PARSER must be xberg, bundle, pdf-tables, pdf-recover, "
                    + "pdf-layout, pdf-layout-dual, docling, paddleocr, paddleocr-photo, paddleocr-diagram, "
                    + "mineru, mineru-text or custom-<id>");
        }
        return load(name, Path.of(required(env, "DOCINDEX_PARSER_PYTHON")),
                Path.of(required(env, "DOCINDEX_PARSER_SCRIPT")), required(env, "DOCINDEX_PARSER_REVISION"));
    }

    private static String required(Map<String, String> env, String key) {
        String value = env.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException(key + " is required");
        return value;
    }

    String profile() {
        return backend + "-v15-" + revision + "-" + digest;
    }

    List<String> command(boolean probe) {
        return List.of(python.toString(), "-I", "-B", script.toString(), backend, digest, probe ? "probe" : "parse");
    }
}
