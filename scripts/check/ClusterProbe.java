import dev.docindex.vector.milvus.MilvusVectors;
import dev.docindex.http.json.JsonEndpoint;
import dev.docindex.rag.*;
import dev.docindex.rag.adapters.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;

/** A fresh JVM per check. The read path never replays or rebuilds the persistent projection. */
public class ClusterProbe {
    public static void main(String[] args) throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var endpoint = new JsonEndpoint(URI.create(System.getenv("DOCINDEX_TEST_STORE_URL")),
                    http, null, Duration.ofSeconds(10), 1);
            try (var index = RagIndex.open(Path.of(args[0]), "cluster", EmbeddingModel.characterNgrams(128),
                    (name, dims) -> new MilvusVectors(endpoint, name, dims))) {
                if ("write".equals(args[1])) {
                    index.put("manual", 1, "old", Splitters.recursive(64));
                    index.put("manual", 2, "pump pressure 001.50 bar", Splitters.recursive(64));
                } else if (index.stats().projectedBatches() != 0) {
                    throw new AssertionError("unexpected replay");
                }
                var hits = index.nearest("pump pressure 001.50 bar", 5);
                if (hits.size() != 1 || hits.getFirst().passage().revision() != 2
                        || !hits.getFirst().passage().text().equals("pump pressure 001.50 bar")) {
                    throw new AssertionError("lost committed evidence");
                }
            }
        }
    }
}
