import dev.docindex.client.DocIndexClient;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.JsonNode;

@EnableAutoConfiguration
class LiveSpring {
    public static void main(String[] args) throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("live", Map.of(
                    "jdocindex.enabled", true, "jdocindex.mode", "remote", "jdocindex.collection", "springtest",
                    "jdocindex.endpoint", args[0], "jdocindex.token", System.getenv("DOCINDEX_HTTP_TOKEN"))));
            context.register(LiveSpring.class);
            context.refresh();
            var client = context.getBean(DocIndexClient.class);
            client.createCollection();
            var hits = client.search("pressure", 2);
            if (!hits.isArray() || !hits.isEmpty()) throw new AssertionError();
            var accepted = client.submit("pump", "manual.txt",
                    "Pump pressure is 001.50 bar.".getBytes(StandardCharsets.UTF_8), "once");
            var id = UUID.fromString(accepted.required("jobId").asText());
            var job = await(client, id, "REVIEW_REQUIRED");
            client.review(id, true, job.required("qualityReportSha256").asText(), "it", "sample", "approve");
            await(client, id, "PUBLISHED");
            if (!client.search("pressure", 2).get(0).required("content").asText().contains("001.50"))
                throw new AssertionError("Missing published measurement");
            client.delete("pump", "remove");
            if (!client.search("pressure", 2).isEmpty()) throw new AssertionError("Deleted document still visible");
            System.out.println("Spring Boot HTTP submit, review, publish, search and delete passed");
        }
    }

    private static JsonNode await(DocIndexClient client, UUID id, String target) throws Exception {
        for (int i = 0; i < 120; i++) {
            var job = client.job(id);
            String status = job.required("businessStatus").asText();
            if (status.equals(target)) return job;
            if (status.equals("FAILED") || status.equals("CANCELLED")) throw new AssertionError(status);
            Thread.sleep(500);
        }
        throw new AssertionError("Timed out awaiting " + target);
    }
}
