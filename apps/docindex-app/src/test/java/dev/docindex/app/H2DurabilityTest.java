package dev.docindex.app;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class H2DurabilityTest {
    @Test void defaultsLocalFilesToSynchronousCommitOnly() {
        String local = "jdbc:h2:file:./tasks;AUTO_SERVER=TRUE";
        assertEquals(local + ";WRITE_DELAY=0", IndexDatabase.durableUrl(local));
        assertEquals(local + ";WRITE_DELAY=0", IndexDatabase.durableUrl(local + ";"));
        for (String url : new String[]{local + ";write_delay=20", "jdbc:h2:mem:test", "jdbc:h2:tcp://localhost/test"}) {
            assertEquals(url, IndexDatabase.durableUrl(url));
        }
    }
}
