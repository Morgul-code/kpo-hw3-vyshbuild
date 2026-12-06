package ru.hse.vyshbuild.analysis.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hse.vyshbuild.analysis.client.ArtifactSource;
import ru.hse.vyshbuild.analysis.client.HttpArtifactSource;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({StoreClientProperties.class, AnalysisExecutionProperties.class})
public class StoreClientConfiguration {
    @Bean
    public ArtifactSource artifactSource(StoreClientProperties properties) {
        return new HttpArtifactSource(properties);
    }
}
