package dev.docindex.boot.embedded;

import dev.docindex.app.JDocIndex;
import dev.docindex.client.DocIndexClient;
import dev.docindex.sdk.LocalIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddedTest {
    @EnableAutoConfiguration
    static class App {}

    private static AnnotationConfigApplicationContext context(Map<String, Object> props) {
        var ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("config", props));
        ctx.register(App.class);
        return ctx;
    }

    @Test void optInAndRemote() {
        try (var ctx = context(Map.of("jdocindex.mode", "embedded"))) {
            ctx.refresh();
            assertTrue(ctx.getBeansOfType(JDocIndex.DocumentProcessor.class).isEmpty());
            assertTrue(ctx.getBeansOfType(DocIndexClient.class).isEmpty());
        }
        try (var ctx = context(Map.of("jdocindex.enabled", true, "jdocindex.mode", "remote",
                "jdocindex.endpoint", "http://localhost:8080", "jdocindex.token", "test",
                "jdocindex.collection", "docs"))) {
            ctx.refresh();
            assertNotNull(ctx.getBean(DocIndexClient.class));
            assertTrue(ctx.getBeansOfType(JDocIndex.DocumentProcessor.class).isEmpty());
        }
    }

    @Test void rejectsInvalidModesAndMissingCredentials() {
        for (String mode : new String[]{"typo", "remote"}) {
            try (var ctx = context(Map.of("jdocindex.enabled", true, "jdocindex.mode", mode))) {
                assertThrows(org.springframework.beans.BeansException.class, ctx::refresh);
            }
        }
    }

    @Test void processingOnlyAndHostOverride() {
        var custom = JDocIndex.processor(JDocIndex.Options.defaults());
        try (var ctx = context(Map.of("jdocindex.enabled", true, "jdocindex.mode", "embedded"))) {
            ctx.registerBean(JDocIndex.DocumentProcessor.class, () -> custom);
            ctx.refresh();
            assertSame(custom, ctx.getBean(JDocIndex.DocumentProcessor.class));
            assertTrue(ctx.getBeansOfType(LocalIndex.class).isEmpty());
        }
    }

    @Test void localLifecycle(@TempDir Path root) throws Exception {
        Path store = root.resolve("index");
        var input = Files.writeString(root.resolve("manual.txt"), "Pump pressure is 001.50 bar.");
        JDocIndex.DocumentProcessor processor;
        try (var ctx = context(Map.of("jdocindex.enabled", true, "jdocindex.mode", "embedded",
                "jdocindex.directory", store.toString()))) {
            ctx.refresh();
            assertTrue(ctx.getBeansOfType(DocIndexClient.class).isEmpty());
            assertFalse(Files.exists(store));
            processor = ctx.getBean(JDocIndex.DocumentProcessor.class);
            var result = processor.process(input, root.resolve("out"));
            String text = Files.readString(result.resolve("document.md"));
            assertTrue(text.contains("001.50 bar"));
            ctx.getBean(LocalIndex.class).put("manual", 1, text);
        }
        assertThrows(IllegalStateException.class, () -> processor.process(input, root));
        try (var reopened = LocalIndex.open(store, "docs")) {
            assertEquals("manual", reopened.search("pressure", 1).getFirst().passage().source());
        }
    }
}
