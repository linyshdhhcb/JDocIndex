package dev.docindex.server;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResponseBudgetTest {
    @Test void rejectBeforeParsingOversizedProvenance() throws Exception {
        var hit = new dev.docindex.task.TaskStore.SearchHit("chunk", "src", 1, 0, "text", "x".repeat(1024), 0);
        assertNull(IndexHttpServer.hits(java.util.List.of(hit), 512));
        assertThrows(java.io.IOException.class, () -> IndexHttpServer.hits(java.util.List.of(hit), 4096));
    }

    @Test void exactUtf8Limit() throws Exception {
        assertEquals(5, IndexHttpServer.serialize("中", 5).length);
        assertNull(IndexHttpServer.serialize("中", 4));
        assertNull(IndexHttpServer.serialize("x".repeat(100000), 512));
    }
}
