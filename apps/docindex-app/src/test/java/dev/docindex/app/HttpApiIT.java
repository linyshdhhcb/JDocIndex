package dev.docindex.app;

import dev.docindex.server.IndexHttpServer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DOCINDEX_TEST_JDBC_URL", matches=".+")
@EnabledIfEnvironmentVariable(named="DOCINDEX_TEST_OLLAMA_MODEL", matches=".+")
@org.junit.jupiter.api.extension.ExtendWith(IsolatedIndexDatabase.class)
class HttpApiIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String token = UUID.randomUUID().toString();
    private String base;
    private HttpClient http;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "0.0.0.0")
    void submitsWithoutWorkerThenReviewsSearchesAndDeletes(String bind, @TempDir Path data) throws Exception {
        var db = PostgresIngestIT.testDatabase();
        JDocIndex.migrate(db);
        var config = new JDocIndex.Config("test-" + UUID.randomUUID(), data,
                URI.create(System.getenv().getOrDefault("DOCINDEX_TEST_OLLAMA_URL","http://127.0.0.1:11434")),
                System.getenv("DOCINDEX_TEST_OLLAMA_MODEL"), JDocIndex.Options.defaults());
        try (var client = HttpClient.newHttpClient(); var index = JDocIndex.open(config, db, client);
             var worker = JDocIndex.worker(config, db, client); var api = new IndexHttpServer(index,0,token,bind)) {
            if (bind == null) assertEquals("127.0.0.1", api.host());
            else assertTrue(java.net.InetAddress.getByName(api.host()).isAnyLocalAddress());
            http = client;
            base = "http://127.0.0.1:" + api.port();
            api.start();
            request("GET","/health","","",200);
            request("POST","/v1/collections","{}","",401);
            request("POST","/v1/collections","x".repeat(65537),"large",413);
            request("POST","/v1/collections","{\"name\":\"docs\"}","create",201);
            request("POST","/v1/index-jobs","text","invalid",400);
            String route = "/v1/index-jobs";
            String id = request("POST",route,"valve 001.50 bar","one",202).required("jobId").asText();
            assertEquals(id,request("POST",route,"valve 001.50 bar","one",202).get("jobId").asText());
            String job = "/v1/jobs/" + id;
            request("POST",job+"/retry","","retry",400);
            assertEquals("CANCELLED",request("POST",job+"/cancel","","cancel",200).get("status").asText());
            job = "/v1/jobs/" + request("POST",route,"valve 002.50 bar","two",202).get("jobId").asText();
            worker.start();
            var report = await(job,"REVIEW_REQUIRED");
            var decision = JSON.writeValueAsString(java.util.Map.of("decision","APPROVE","actor","test",
                    "reportHash",report.required("qualityReportSha256").asText()));
            request("POST",job+"/review",decision,"approval",200);
            await(job,"PUBLISHED");
            String advanced = """
                    {"collection":"docs","query":"valve","sources":["pump/manual"],"neighbors":1,
                     "expansions":["pressure"],"phraseBoost":0.2,"relevance":0.8}
                    """;
            var ranked = request("POST","/v1/search/advanced",advanced,"q",200).get(0);
            assertTrue(ranked.path("trace").size() >= 2);
            assertEquals("pump/manual", ranked.at("/hit/sourceKey").asText());
            assertFalse(ranked.path("context").isEmpty());
            String search = "{\"collection\":\"docs\",\"query\":\"valve\"}";
            assertTrue(request("POST","/v1/search",search,"q",200).get(0).get("content").asText().contains("002.50"));
            request("DELETE","/v1/sources/pump%2Fmanual","","remove",200);
            assertTrue(request("POST","/v1/search",search,"q",200).isEmpty());
        }
    }

    private JsonNode await(String job, String expected) throws Exception {
        for (int i=0;i<300;i++) {
            var result = request("GET",job,"","read",200);
            if (expected.equals(result.get("businessStatus").asText())) return result;
            Thread.sleep(200);
        }
        return fail("No " + expected);
    }

    private JsonNode request(String method,String path,String body,String key,int expected) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30))
                .method(method,HttpRequest.BodyPublishers.ofString(body));
        if (!key.isEmpty()) req.header("Authorization","Bearer " + token).header("Idempotency-Key",key);
        req.header("X-Collection","docs").header("X-Filename",key.equals("invalid") ? "../bad.txt" : "valve.txt")
                .header("X-Source-Key","pump/manual");
        var response = http.send(req.build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(),path);
        return JSON.readTree(response.body());
    }
}
