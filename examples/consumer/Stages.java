import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.app.JDocIndex;
import dev.docindex.core.chunk.HeadingChunker;
import dev.docindex.core.clean.DocumentCleaner;
import dev.docindex.core.parser.MarkdownIrParser;
import dev.docindex.core.snapshot.LocalInputSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Run exactly one stage. For clean and chunk supply UTF-8 Markdown, not a PDF. */
public final class Stages {
    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !List.of("parse", "clean", "chunk").contains(args[0])) {
            throw new IllegalArgumentException("Stages (parse|clean|chunk) INPUT WORK_DIRECTORY");
        }
        Path input = Path.of(args[1]);
        Path work = Path.of(args[2]);
        if (args[0].equals("parse")) {
            try (var processor = JDocIndex.processor(JDocIndex.Options.defaults())) {
                Path result = processor.parse(input, work);
                System.out.println(Files.readString(result.resolve("document.md")));
            }
            return;
        }

        var snapshot = new LocalInputSnapshotStore(work.resolve("snapshots"), 8L * 1024 * 1024).capture(input);
        var document = new MarkdownIrParser().parse(snapshot, Files.readString(snapshot.path()));
        if (args[0].equals("clean")) {
            var result = new DocumentCleaner().clean(document);
            for (var block : result.blocks()) System.out.println(block.cleanedContent());
        } else {
            var scope = new Scope("example", "notes", snapshot.sha256(), 1);
            for (var chunk : new HeadingChunker(2048).chunkRaw(document, scope)) {
                System.out.println(chunk.ordinal() + " " + chunk.text());
            }
        }
    }
}
