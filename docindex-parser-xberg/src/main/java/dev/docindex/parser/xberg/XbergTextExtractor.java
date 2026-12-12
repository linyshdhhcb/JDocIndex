package dev.docindex.parser.xberg;

import io.xberg.ExtractInput;
import io.xberg.ExtractInputKind;
import io.xberg.ExtractedDocument;
import io.xberg.ExtractionConfig;
import io.xberg.OcrConfig;
import io.xberg.OutputFormat;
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
        return extract(snapshot, ExtractionConfig.builder().build());
    }

    public String extractMarkdown(Path snapshot) throws IOException {
        return extract(snapshot, ExtractionConfig.builder().withOutputFormat(new OutputFormat.Markdown()).build());
    }

    public String extractMarkdown(Path snapshot, Path tessdata, List<String> languages) throws IOException {
        var ocr = OcrConfig.builder().withBackend("tesseract").withTessdataPath(tessdata)
                .withLanguage(languages).build();
        return extract(snapshot, ExtractionConfig.builder().withOutputFormat(new OutputFormat.Markdown())
                .withOcr(ocr).build());
    }

    private String extract(Path snapshot, ExtractionConfig config) throws IOException {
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
            documents = Xberg.extract(input, config).results();
        } catch (XbergRsException exception) {
            throw new IOException("Xberg could not extract text from " + localFile.getFileName(), exception);
        }

        if (documents == null || documents.size() != 1 || documents.getFirst() == null) {
            throw new IOException("Xberg did not return one document for " + localFile.getFileName());
        }
        var document = documents.getFirst();
        if (document.ocrPageFailures() != null && !document.ocrPageFailures().isEmpty()) {
            throw new IOException("Xberg reported OCR failures on " + document.ocrPageFailures().size() + " page(s)");
        }
        String content = document.content();
        if (content == null || content.isBlank()) {
            throw new IOException("Xberg returned empty text for " + localFile.getFileName());
        }
        return content;
    }
}
