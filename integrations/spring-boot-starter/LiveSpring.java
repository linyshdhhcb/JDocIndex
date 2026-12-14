import dev.docindex.client.DocIndexClient;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

@EnableAutoConfiguration
class LiveSpring {
    public static void main(String[] args) throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("live", Map.of(
                    "jdocindex.enabled", true, "jdocindex.collection", "springtest",
                    "jdocindex.endpoint", args[0], "jdocindex.token", System.getenv("DOCINDEX_HTTP_TOKEN"))));
            context.register(LiveSpring.class);
            context.refresh();
            var client = context.getBean(DocIndexClient.class);
            client.createCollection();
            var hits = client.search("pressure", 2);
            if (!hits.isArray() || !hits.isEmpty()) throw new AssertionError();
            System.out.println("Spring Boot collection creation and empty search passed");
        }
    }
}
