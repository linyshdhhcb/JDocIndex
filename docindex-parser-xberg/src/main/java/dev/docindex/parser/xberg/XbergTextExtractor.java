package dev.docindex.parser.xberg;

import io.xberg.ExtractInput;
import io.xberg.ExtractInputKind;
import io.xberg.ExtractedDocument;
import io.xberg.ExtractionConfig;
import io.xberg.Xberg;
import io.xberg.XbergRsException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Extracts the text of a single local snapshot using the Xberg Java binding.
 */
public final class XbergTextExtractor {

    public String extract(Path snapshot) throws IOException {
        Path localFile = snapshot.toRealPath();
        if (!Files.isRegularFile(localFile)) {
            throw new IOException("The document snapshot must be a regular file: " + localFile);
        }

        ExtractInput input = ExtractInput.builder()
                .withKind(ExtractInputKind.URI)
                .withUri(localFile.toString())
                .build();
        List<ExtractedDocument> documents;
        try {
            documents = Xberg.extract(input, ExtractionConfig.builder().build()).results();
        } catch (XbergRsException exception) {
            throw new IOException("Xberg could not extract text from " + localFile.getFileName(), exception);
        }

        if (documents == null || documents.size() != 1 || documents.getFirst() == null) {
            throw new IOException("Xberg did not return one document for " + localFile.getFileName());
        }
        String content = documents.getFirst().content();
        if (content == null || content.isBlank()) {
            throw new IOException("Xberg returned empty text for " + localFile.getFileName());
        }
        return content;
    }
}
