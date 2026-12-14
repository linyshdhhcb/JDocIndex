package dev.docindex.app;

import dev.docindex.server.IndexHttpServer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpBindTest {
    @Test void onlyExplicitContainerAddressEnablesWildcard() {
        assertEquals("127.0.0.1", IndexHttpServer.bindAddress(null));
        assertEquals("127.0.0.1", IndexHttpServer.bindAddress("127.0.0.1"));
        assertEquals("0.0.0.0", IndexHttpServer.bindAddress("0.0.0.0"));
        for (String invalid : new String[] {"", "*", "example.org", "0.0.0.0:8080"}) {
            assertThrows(IllegalArgumentException.class, () -> IndexHttpServer.bindAddress(invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> new IndexHttpServer(null, 0, "short", "0.0.0.0"));
    }
}
