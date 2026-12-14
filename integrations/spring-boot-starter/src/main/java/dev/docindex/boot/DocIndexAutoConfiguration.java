package dev.docindex.boot;

import dev.docindex.client.DocIndexClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import java.net.URI;

@AutoConfiguration
@ConditionalOnProperty(prefix = "jdocindex", name = "enabled", havingValue = "true")
public class DocIndexAutoConfiguration {
    public DocIndexAutoConfiguration(Environment environment) {
        String mode = environment.getProperty("jdocindex.mode", "remote");
        if (!"remote".equalsIgnoreCase(mode) && !"embedded".equalsIgnoreCase(mode)) {
            throw new IllegalArgumentException("jdocindex.mode must be remote or embedded");
        }
        if ("embedded".equalsIgnoreCase(mode) && !org.springframework.util.ClassUtils.isPresent(
                "dev.docindex.boot.embedded.EmbeddedAutoConfiguration", getClass().getClassLoader())) {
            throw new IllegalStateException("Embedded mode requires jdocindex-spring-boot-starter and JDK 25");
        }
    }

    @Bean
    @ConditionalOnProperty(prefix = "jdocindex", name = "mode", havingValue = "remote", matchIfMissing = true)
    @ConditionalOnMissingBean
    DocIndexClient docIndexClient(Environment properties) {
        return new DocIndexClient(URI.create(properties.getRequiredProperty("jdocindex.endpoint")),
                properties.getRequiredProperty("jdocindex.token"),
                properties.getRequiredProperty("jdocindex.collection"));
    }
}
