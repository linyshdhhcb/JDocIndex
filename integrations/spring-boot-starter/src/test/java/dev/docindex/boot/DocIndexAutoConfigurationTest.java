package dev.docindex.boot;

import dev.docindex.client.DocIndexClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DocIndexAutoConfigurationTest {
    @EnableAutoConfiguration
    static class App {}

    @Test void loadsViaImportsOnlyWhenEnabledAndRespectsApplicationBean() {
        for (int mode = 0; mode < 3; mode++) {
            try (var ctx = new AnnotationConfigApplicationContext()) {
                ctx.register(App.class);
                if (mode > 0) ctx.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("input", Map.of("jdocindex.enabled", "true",
                                "jdocindex.endpoint", "http://127.0.0.1:1", "jdocindex.collection", "docs",
                                "jdocindex.token", "local-configuration-only")));
                var custom = new DocIndexClient(URI.create("http://localhost:2"), "test", "override");
                if (mode == 2) ctx.registerBean(DocIndexClient.class, () -> custom);
                ctx.refresh();
                assertEquals(mode == 0 ? 0 : 1, ctx.getBeansOfType(DocIndexClient.class).size());
                if (mode == 2) assertSame(custom, ctx.getBean(DocIndexClient.class));
            }
        }
    }
}
