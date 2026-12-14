package dev.docindex.boot.embedded;

import dev.docindex.app.JDocIndex;
import dev.docindex.sdk.LocalIndex;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.nio.file.Path;

/** Local document processing and optional single-writer search for trusted applications. */
@AutoConfiguration
@ConditionalOnProperty(prefix = "jdocindex", name = "enabled", havingValue = "true")
@ConditionalOnProperty(prefix = "jdocindex", name = "mode", havingValue = "embedded")
public class EmbeddedAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    JDocIndex.Options jdocindexOptions() {
        return JDocIndex.Options.defaults();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    JDocIndex.DocumentProcessor documentProcessor(JDocIndex.Options options) {
        return JDocIndex.processor(options);
    }

    @Bean(destroyMethod = "close")
    @Lazy
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "jdocindex", name = "directory")
    LocalIndex localIndex(Environment environment) throws IOException, InterruptedException {
        String directory = environment.getRequiredProperty("jdocindex.directory");
        if (directory.isBlank()) throw new IllegalArgumentException("jdocindex.directory must not be blank");
        return LocalIndex.open(Path.of(directory), environment.getProperty("jdocindex.collection", "docs"));
    }
}
