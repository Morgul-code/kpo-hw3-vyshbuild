package ru.hse.vyshbuild.gateway.config;

import jakarta.servlet.MultipartConfigElement;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

@Configuration(proxyBeanMethods = false)
public class GatewayMultipartConfiguration {
    @Bean
    public MultipartConfigElement multipartConfigElement(ServiceClientProperties properties) {
        long maxFileSize = properties.maxUploadSize().toBytes();
        long maxRequestSize = Math.addExact(maxFileSize, DataSize.ofMegabytes(1).toBytes());
        return new MultipartConfigElement("", maxFileSize, maxRequestSize, 0);
    }
}
