package dev.docindex.app;

import dev.docindex.core.parser.TextParserWorker;
import dev.docindex.parser.xberg.XbergTextExtractor;

import java.io.IOException;
import java.nio.file.Path;

/** One-shot Xberg worker. Its working directory contains the parser request. */
public final class XbergWorkerMain {
    private XbergWorkerMain() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 0) {
            throw new IllegalArgumentException("Set the working directory to the parser attempt");
        }
        TextParserWorker.run(Path.of("").toAbsolutePath(), new XbergTextExtractor()::extractMarkdown);
    }
}
