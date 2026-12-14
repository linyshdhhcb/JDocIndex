package example;

import dev.docindex.app.JDocIndex;
import dev.docindex.client.DocIndexClient;
import dev.docindex.sdk.LocalIndex;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Process a document locally, optionally index approved input, or query a remote collection. */
@SpringBootApplication
public class Demo {
    public static void main(String[] args) throws Exception {
        var app = new SpringApplication(Demo.class);
        app.setDefaultProperties(Map.of("jdocindex.enabled", "true",
                "jdocindex.mode", "embedded", "jdocindex.directory", "./demo-index",
                "jdocindex.collection", "docs"));
        try (var ctx = app.run(args)) {
            if (ctx.getEnvironment().getRequiredProperty("jdocindex.mode").equalsIgnoreCase("remote")) {
                System.out.println(ctx.getBean(DocIndexClient.class).search("pressure", 5));
                return;
            }
            if (args.length == 0) throw new IllegalArgumentException("Pass a local document path");
            var processor = ctx.getBean(JDocIndex.DocumentProcessor.class);
            Path output = processor.process(Path.of(args[0]), Path.of("demo-output"));
            if (Files.readString(output.resolve("document.md")).isBlank()) throw new IllegalStateException("Empty file");
            System.out.println("Review " + output.resolve("quality-report.json"));
            // Provide a source ID, revision and query only for an input cleared for indexing.
            if (args.length == 1) return;
            if (args.length != 4) throw new IllegalArgumentException("Expected FILE [SOURCE REVISION QUERY]");
            var index = ctx.getBean(LocalIndex.class);
            index.put(args[1], Long.parseLong(args[2]), Files.readString(output.resolve("document.md")));
            for (var hit : index.search(args[3], 5)) System.out.println(hit.passage().text());
        }
    }
}
