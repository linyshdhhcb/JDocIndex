package dev.docindex.rag.adapters;

import dev.docindex.http.json.JsonEndpoint;
import com.sun.net.httpserver.HttpServer;
import dev.docindex.rag.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.*;
import java.net.http.*;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DifyTest {
    private static final String VALID = """
            {"knowledge_id":"books","query":"索引","retrieval_setting":{"top_k":2,"score_threshold":0.5}}
            """;

    @Test void authenticatesAndRoutesRealHttp(@TempDir Path root) throws Exception {
        try (var index = RagIndex.open(root, "books", EmbeddingModel.characterNgrams(128), MemoryVectors::new);
             var client = HttpClient.newHttpClient()) {
            index.put("manual", 1, "建立索引", Splitters.recursive(30));
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
            server.createContext("/retrieval", new DifyKnowledge("books", "test",
                    (q, k) -> index.search(q, k, k, 1, 1, java.util.List.of(), null), 1));
            server.start();
            try {
                var url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/retrieval");
                var req = HttpRequest.newBuilder(url).POST(HttpRequest.BodyPublishers.ofString(VALID));
                assertEquals(401, client.send(req.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
                var endpoint = new JsonEndpoint(url.resolve("/"), client, "test", java.time.Duration.ofSeconds(5), 1);
                var probe = """
                        {"knowledge_id":"","query":"","retrieval_setting":{"top_k":1,"score_threshold":0.0}}
                        """;
                for (var body : java.util.List.of("", probe)) {
                    var request = HttpRequest.newBuilder(url).POST(HttpRequest.BodyPublishers.ofString(body));
                    assertEquals(401, client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
                    var response = client.send(request.header("Authorization", "Bearer test").build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, response.statusCode());
                    assertEquals("{\"records\":[]}", response.body());
                }
                var row = endpoint.call("POST", "retrieval", AdapterJson.JSON.readTree(VALID), "Bearer")
                        .path("records").get(0);
                assertEquals("建立索引", row.get("content").textValue());
                assertTrue(row.path("metadata").has("chunk_id"));
                for (var body : java.util.List.of(VALID.replace("books", "other"), VALID.replace(":2", ":999"),
                        VALID.replace("\"query\"", "\"metadata_condition\":{},\"query\""))) {
                    assertThrows(JsonEndpoint.Status.class, () -> endpoint.call("POST", "retrieval",
                            AdapterJson.JSON.readTree(body), "Bearer"));
                }
            } finally {
                server.stop(0);
            }
        }
    }
}
