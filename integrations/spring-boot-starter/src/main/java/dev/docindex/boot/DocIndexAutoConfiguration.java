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
    @Bean
    @ConditionalOnMissingBean
    DocIndexClient docIndexClient(Environment properties) {
        return new DocIndexClient(URI.create(properties.getRequiredProperty("jdocindex.endpoint")),
                properties.getRequiredProperty("jdocindex.token"),
                properties.getRequiredProperty("jdocindex.collection"));
    }
}
