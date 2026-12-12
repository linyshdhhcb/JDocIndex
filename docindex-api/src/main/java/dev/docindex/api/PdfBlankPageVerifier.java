package dev.docindex.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

/** Independent evidence for original PDF pages without content streams or annotations. */
public interface PdfBlankPageVerifier {
    String version();

    Set<Integer> confirmedBlankPages(Path snapshot, int expectedPages) throws IOException;
}
