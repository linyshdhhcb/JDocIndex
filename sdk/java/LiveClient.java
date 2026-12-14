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
        String key = "pump+local";
        var bytes = "Pump pressure 002.75 bar.".getBytes(StandardCharsets.UTF_8);
        var accepted = client.submit(key, "sample.txt", bytes, "sample");
        UUID id = UUID.fromString(accepted.required("jobId").asText());
        var job = await(client, id, "REVIEW_REQUIRED");
        client.review(id, true, job.required("qualityReportSha256").asText(), "live-test", "known sample", "approve");
        await(client, id, "PUBLISHED");
        var hits = client.search("pressure", 2);
        if (!hits.get(0).required("content").asText().contains("002.75")) throw new AssertionError();
        client.delete(key, "remove");
        if (!client.search("pressure", 2).isEmpty()) throw new AssertionError("Deleted hit");
        System.out.println("JDK " + jdk + " live client passed");
    }
}
