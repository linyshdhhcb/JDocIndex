package dev.docindex.server;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CollectionLimitsTest {
    @Test void isolatesWindowsAndInflight() {
        var limits = new CollectionLimits(1, 2);
        assertTrue(limits.enter("a", 0));
        assertFalse(limits.enter("a", 1));
        assertTrue(limits.enter("b", 1));
        limits.leave("a");
        assertTrue(limits.enter("a", 2));
        limits.leave("a");
        assertFalse(limits.enter("a", 3));
        assertTrue(limits.enter("a", 60_000_000_000L));
        assertFalse(limits.enter("b", 61_000_000_000L));
    }
}
