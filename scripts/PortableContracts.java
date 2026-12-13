import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Export only the existing public task values under their original binary names. */
class PortableContracts {
    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]);
        Path output = Files.createDirectories(Path.of(args[1]));
        var compiler = ToolProvider.getSystemJavaCompiler();
        var contracts = Map.of(
                "PostgresCollections", Set.of("CollectionProfile", "SearchHit"),
                "PostgresIngestRequests", Set.of("IngestResult", "JobInfo", "Deletion"),
                "PostgresIndexWork", Set.of("Decision", "Recovery", "Review"));
        try (var files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            for (var type : contracts.entrySet()) {
                String name = type.getKey();
                var path = input.resolve(name + ".java");
                var task = (JavacTask) compiler.getTask(null, files, null, List.of("-proc:none"), null,
                        files.getJavaFileObjectsFromPaths(List.of(path)));
                var unit = task.parse().iterator().next();
                var positions = Trees.instance(task).getSourcePositions();
                var source = Files.readString(path);
                var values = new StringBuilder();
                var required = new HashSet<>(type.getValue());
                for (var member : ((ClassTree) unit.getTypeDecls().getFirst()).getMembers()) {
                    if (member instanceof ClassTree nested && required.remove(nested.getSimpleName().toString())) {
                        values.append(source, Math.toIntExact(positions.getStartPosition(unit, member)),
                                Math.toIntExact(positions.getEndPosition(unit, member))).append('\n');
                    }
                }
                if (!required.isEmpty()) throw new IllegalStateException("Missing " + required);
                Files.writeString(output.resolve(name + ".java"), """
                        package dev.docindex.store.postgres;
                        import dev.docindex.api.EmbeddingText;
                        import java.util.*;
                        public final class %s {
                            private %s() {}
                            %s
                        }
                        """.formatted(name, name, values));
            }
        }
        Files.copy(input.resolve("PostgresHashes.java"), output.resolve("PostgresHashes.java"));
    }
}
