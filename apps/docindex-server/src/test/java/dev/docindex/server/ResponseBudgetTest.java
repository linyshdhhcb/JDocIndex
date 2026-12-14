package dev.docindex.server;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResponseBudgetTest {
    @Test void exactUtf8Limit() throws Exception {
        assertEquals(5, IndexHttpServer.serialize("中", 5).length);
        assertNull(IndexHttpServer.serialize("中", 4));
        assertNull(IndexHttpServer.serialize("x".repeat(100000), 512));
    }
}
