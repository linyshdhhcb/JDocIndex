package dev.docindex.app;

import dev.docindex.server.IndexHttpServer;

import dev.docindex.task.TaskStore.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HttpDocumentationTest {
    private static final String TOKEN = "documentation-test-credential";
    private final ObjectMapper json = new ObjectMapper();

    @Test void validatesSearchLimitBeforeCoercion() throws Exception {
        assertEquals(5, IndexHttpServer.searchLimit(json.readTree("{}")));
        for (String value : java.util.List.of("null", "true", "1.5", "0", "101", "4294967297", "\"5\"")) {
            var body = json.createObjectNode();
            body.set("limit", json.readTree(value));
            assertThrows(IllegalArgumentException.class, () -> IndexHttpServer.searchLimit(body));
        }
    }

    private String read(HttpClient client, int port, String path, int status, String type) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), path);
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith(type));
        assertFalse(response.body().contains(TOKEN));
        return response.body();
    }

    @Test void servesBundledUiAndContractWithoutExposingJobData() throws Exception {
        try (var server = new IndexHttpServer(null, 0, TOKEN, null); var http = HttpClient.newHttpClient()) {
            server.start();
            int port = server.port();
            assertTrue(read(http, port, "/swagger-ui/", 200, "text/html").contains("swagger-ui-bundle.js"));
            assertTrue(read(http, port, "/swagger-ui/init.js", 200, "text/javascript").contains("/openapi.json"));
            assertTrue(read(http, port, "/swagger-ui/swagger-ui-bundle.js", 200, "text/javascript").contains("SwaggerUIBundle"));
            assertTrue(read(http, port, "/swagger-ui/swagger-ui.css", 200, "text/css").contains(".swagger-ui"));
            read(http, port, "/swagger-ui/unknown", 401, "application/json");
            read(http, port, "/v1/jobs/test", 401, "application/json");
            JsonNode spec = json.readTree(read(http, port, "/openapi.json", 200, "application/json"));
            assertEquals("3.0.3", spec.required("openapi").asText());
            assertEquals("bearer", spec.at("/components/securitySchemes/bearerAuth/scheme").asText());
            assertTrue(spec.at("/security/0/bearerAuth").isArray());
            assertTrue(spec.at("/paths/~1health/get/security").isEmpty());
            assertEquals(Set.of("/metrics", "/health", "/v1/collections", "/v1/index-jobs", "/v1/jobs/{id}",
                    "/v1/jobs/{id}/retry", "/v1/jobs/{id}/review", "/v1/jobs/{id}/cancel", "/v1/search",
                    "/v1/search/advanced", "/v1/search/rerank", "/v1/sources/{sourceKey}"), names(spec.required("paths")));
            var codes = spec.at("/components/schemas/Error/properties/errorCode/enum");
            for (var code : Set.of("COLLECTION_LIMIT", "FORBIDDEN", "RESPONSE_TOO_LARGE", "VECTOR_UNAVAILABLE",
                    "RERANK_DISABLED", "RERANK_INVALID", "RERANK_TIMEOUT"))
                assertTrue(codes.toString().contains("\"" + code + "\""));
            assertTrue(codes.toString().contains("\"SNAPSHOT_MISMATCH\""));
            assertEquals(14, spec.at("/components/schemas/StrictSearch/required").size());
            assertEquals(4096, spec.at("/components/schemas/StrictSearch/properties/sources/maxItems").asInt());
            assertTrue(spec.at("/paths/~1v1~1search~1advanced/post/responses/409").isObject());
            assertEquals(4, spec.at("/components/schemas/StrictResponse/required").size());
            assertEquals(7, spec.at("/components/schemas/RerankRequest/required").size());
            assertTrue(spec.at("/components/schemas/RerankRequest/properties/candidateIds/uniqueItems").asBoolean());
            assertFalse(spec.at("/components/schemas/RerankRequest/additionalProperties").asBoolean(true));
            checkReferences(spec, spec);
            checkSchema(spec, "Collection", CollectionProfile.class);
            checkSchema(spec, "Submission", IngestResult.class);
            checkSchema(spec, "Job", JobInfo.class, "businessStatus");
            checkSchema(spec, "Recovery", Recovery.class);
            checkSchema(spec, "Review", Review.class);
            checkSchema(spec, "Hit", IndexHttpServer.Hit.class);
            checkSchema(spec, "Deletion", Deletion.class);
        }
    }

    private static Set<String> names(JsonNode object) {
        var result = new HashSet<String>();
        object.fieldNames().forEachRemaining(result::add);
        return result;
    }

    private static void checkReferences(JsonNode spec, JsonNode node) {
        if (node.has("$ref")) {
            String ref = node.get("$ref").asText();
            assertTrue(ref.startsWith("#/"));
            assertFalse(spec.at(ref.substring(1)).isMissingNode(), ref);
        }
        node.forEach(child -> checkReferences(spec, child));
    }

    private static void checkSchema(JsonNode spec, String name, Class<?> type, String... extra) {
        var expected = new HashSet<>(Arrays.asList(extra));
        for (var component : type.getRecordComponents()) expected.add(component.getName());
        assertEquals(expected, names(spec.at("/components/schemas/" + name + "/properties")), name);
    }
}
