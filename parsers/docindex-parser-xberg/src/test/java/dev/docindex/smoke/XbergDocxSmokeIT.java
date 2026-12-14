package dev.docindex.smoke;

import dev.docindex.api.InputSnapshot;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import dev.docindex.parser.xberg.XbergTextExtractor;
import io.xberg.Xberg;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class XbergDocxSmokeIT {

    @Test
    void extractsKnownTextThroughTheNativeBinding(@TempDir Path workDirectory)
            throws IOException, URISyntaxException {
        Path bindingJar = Path.of(Xberg.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String libraryName = System.mapLibraryName("xberg_ffi");
        try (JarFile binding = new JarFile(bindingJar.toFile())) {
            assertTrue(binding.stream().anyMatch(entry -> entry.getName().startsWith("natives/")
                            && entry.getName().endsWith("/" + libraryName)),
                    "Xberg Java binding is missing the bundled " + libraryName);
        }

        LocalInputSnapshotStore snapshotStore = new LocalInputSnapshotStore(workDirectory, 1024 * 1024);
        InputSnapshot snapshot;
        try (InputStream sample = getClass().getResourceAsStream("/fixtures/p0a-sample.docx")) {
            if (sample == null) {
                throw new IOException("Missing DOCX fixture");
            }
            snapshot = snapshotStore.capture(sample, "p0a-sample.docx");
        }
        assertEquals("963ed1c8d8e29b6c864d8ae2f3eb241091bac2e0cc187586b2956b0a53844eed", snapshot.sha256());

        System.out.printf("Xberg smoke environment: %s %s, %s %s, temporary directory %s%n",
                System.getProperty("os.name"), System.getProperty("os.arch"),
                System.getProperty("java.vendor"), Runtime.version(), System.getProperty("java.io.tmpdir"));
        System.out.println("Xberg Java binding: " + bindingJar.getFileName());
        String content = new XbergTextExtractor().extract(snapshot.path());

        assertTrue(content.contains("JDocIndex P0A Native Smoke"), "DOCX title was not extracted");
        assertTrue(content.contains("原生文档解析验证"), "Chinese paragraph was not extracted");
        System.out.printf("Xberg extracted both DOCX markers from %d characters.%n", content.length());
    }
}
