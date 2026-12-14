package dev.docindex.rag.adapters;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

class RemoteStoreIT {
    @Test
    @EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_STORE", matches = ".+")
    void remoteLifecycle(@TempDir Path dir) throws Exception {
        RemoteLifecycle.run(dir);
    }
}
