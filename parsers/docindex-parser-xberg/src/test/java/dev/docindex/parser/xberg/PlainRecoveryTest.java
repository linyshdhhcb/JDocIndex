package dev.docindex.parser.xberg;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PlainRecoveryTest {
    @Test void retainLostEvidenceButRejectMalformedInputs(@TempDir Path dir) throws Exception {
        for (String ext : new String[]{"txt", "md", "csv", "tsv"}) {
            var file = Files.writeString(dir.resolve("data." + ext), "压力 001.50 bar");
            for (String damaged : new String[]{"压力 1.50 bar", "压力", "压� 001.50 bar"}) {
                var result = XbergTextExtractor.recoverPlainText(file, damaged);
                assertEquals("压力 001.50 bar", result.markdown());
                assertEquals("xberg-fallback", result.diagnostics().warnings().getFirst().source());
                assertNull(result.structure());
            }
            assertNull(XbergTextExtractor.recoverPlainText(file, "**压力** 001.50 bar"));
            Files.write(file, new byte[]{(byte) 0xff, 10});
            assertNull(XbergTextExtractor.recoverPlainText(file, "�"));
        }
        assertNull(XbergTextExtractor.recoverPlainText(dir.resolve("source.pdf"), "truncated"));
    }
}
