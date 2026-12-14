import dev.docindex.client.DocIndexClient;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;

/** Run only against the disposable test server started by check.py. */
class LiveClient {
    static JsonNode await(DocIndexClient client, UUID id, String state) throws Exception {
        for (int i = 0; i < 120; i++) {
            var job = client.job(id);
            String status = job.required("businessStatus").asText();
            if (state.equals(status)) return job;
            if (status.equals("FAILED") || status.equals("CANCELLED")) throw new AssertionError(status);
            Thread.sleep(500);
        }
        throw new AssertionError(state);
    }

    public static void main(String[] args) throws Exception {
        int jdk = Runtime.version().feature();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 1);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(new byte[16 * 1024 * 1024 + 1]);
            }
        });
        server.start();
        try {
            var local = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            new DocIndexClient(local, "dummy", "docs", 1024).search("pressure", 1);
            throw new AssertionError("oversized response accepted");
        } catch (java.io.IOException expected) {
            if (!expected.toString().contains("response too large")) throw expected;
        } finally {
            server.stop(0);
        }
        var endpoint = URI.create(args[0]);
        String collection = "client" + jdk;
        var client = new DocIndexClient(endpoint, System.getenv("DOCINDEX_HTTP_TOKEN"), collection);
        try {
            new DocIndexClient(endpoint, "invalid", collection).search("pressure", 2);
            throw new AssertionError("Missing authentication");
        } catch (DocIndexClient.Failure expected) {
            if (expected.status() != 401) throw expected;
        }
        client.createCollection();
        if ("1".equals(System.getenv("JDI_WPS_CHECK"))) {
            var file = java.nio.file.Path.of(System.getenv("JDI_WPS_DOCX"));
            verify(client, "converted.docx", java.nio.file.Files.readAllBytes(file), "wps-docx");
        } else if ("1".equals(System.getenv("JDI_BUNDLE_CHECK"))) {
            for (String ext : new String[]{"zip", "epub", "wps", "eml", "ofd"}) {
                var file = java.nio.file.Path.of(System.getenv("JDI_SAMPLE_ROOT"), "sample." + ext);
                verify(client, file.getFileName().toString(), java.nio.file.Files.readAllBytes(file), ext);
            }
        } else {
            verify(client, "sample.txt", "Pump pressure 002.75 bar.".getBytes(StandardCharsets.UTF_8), "txt");
        }
        System.out.println("JDK " + jdk + " live client passed");
    }

    static void verify(DocIndexClient client, String filename, byte[] bytes, String ext) throws Exception {
        String key = "pump+local" + ext;
        var accepted = client.submit(key, filename, bytes, "sample" + ext);
        UUID id = UUID.fromString(accepted.required("jobId").asText());
        var job = await(client, id, "REVIEW_REQUIRED");
        client.review(id, true, job.required("qualityReportSha256").asText(), "live-test", "known sample", "approve" + ext);
        await(client, id, "PUBLISHED");
        String query = ext.equals("wps-docx") ? System.getenv("JDI_WPS_TEXT") : "pressure";
        var hits = client.search(query, 2);
        if (!hits.get(0).required("content").asText().contains(ext.equals("wps-docx") ? query : "002.75")) throw new AssertionError();
        client.delete(key, "remove" + ext);
        if (!client.search(query, 2).isEmpty()) throw new AssertionError("Deleted hit");
        System.out.println(ext + " published, retrieved and deleted");
    }
}
