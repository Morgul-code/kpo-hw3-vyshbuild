package ru.hse.vyshbuild.store.config;

import jakarta.servlet.MultipartConfigElement;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;
import ru.hse.vyshbuild.store.storage.FileStorage;
import ru.hse.vyshbuild.store.storage.LocalFileStorage;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StorageProperties.class)
public class StorageConfiguration {
    @Bean
    public FileStorage fileStorage(StorageProperties properties) {
        return new LocalFileStorage(properties.root(), properties.maxFileSize().toBytes());
    }

    @Bean
    public MultipartConfigElement multipartConfigElement(StorageProperties properties) {
        long maxFileSize = properties.maxFileSize().toBytes();
        long maxRequestSize = Math.addExact(maxFileSize, DataSize.ofMegabytes(1).toBytes());
        return new MultipartConfigElement("", maxFileSize, maxRequestSize, 0);
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
