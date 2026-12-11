package dev.docindex.core.parser;

import java.io.IOException;
import java.nio.file.Path;

/** Worker side of the text parser protocol for one attempt. */
public final class TextParserWorker {
    private TextParserWorker() {
    }

    public static void run(Path attempt, Extractor extractor) throws IOException {
        var request = ParserFiles.read(attempt.resolve(ParserFiles.REQUEST), ParserFiles.REQUEST_LIMIT,
                ParserFiles.Request.class);
        if (request.version() != ParserFiles.VERSION || request.inputPath() == null) {
            throw new IOException("Unsupported or invalid parser request");
        }
        int limit = ParserFiles.requireResultLimit(request.maxResultBytes());
        Path input = Path.of(request.inputPath());
        ForkedTextParser.verifySnapshot(input, request.sizeBytes(), request.inputSha256());
        String markdown = extractor.extract(input);
        if (markdown == null || markdown.isBlank()) {
            throw new IOException("Parser worker extracted no document text");
        }
        ParserFiles.write(attempt.resolve(ParserFiles.RESULT), limit,
                new ParserFiles.Response(ParserFiles.VERSION, request.inputSha256(), markdown));
    }

    @FunctionalInterface
    public interface Extractor {
        String extract(Path snapshot) throws IOException;
    }
}
