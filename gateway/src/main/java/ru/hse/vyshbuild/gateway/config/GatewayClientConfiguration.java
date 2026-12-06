package ru.hse.vyshbuild.gateway.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.GatewayHttpTransport;
import ru.hse.vyshbuild.gateway.client.HttpAnalysisClient;
import ru.hse.vyshbuild.gateway.client.HttpStoreClient;
import ru.hse.vyshbuild.gateway.client.RemoteService;
import ru.hse.vyshbuild.gateway.client.StoreClient;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ServiceClientProperties.class)
public class GatewayClientConfiguration {
    @Bean(destroyMethod = "close")
    public StoreClient storeClient(ServiceClientProperties properties, JsonMapper mapper) {
        var transport = new GatewayHttpTransport(RemoteService.STORE, properties.store(),
                properties.maxJsonSize().toBytes(), mapper);
        return new HttpStoreClient(transport, properties.maxUploadSize().toBytes(), properties.maxDownloadSize().toBytes());
    }

    @Bean(destroyMethod = "close")
    public AnalysisClient analysisClient(ServiceClientProperties properties, JsonMapper mapper) {
        return new HttpAnalysisClient(new GatewayHttpTransport(RemoteService.ANALYSIS, properties.analysis(),
                properties.maxJsonSize().toBytes(), mapper));
    }
}
