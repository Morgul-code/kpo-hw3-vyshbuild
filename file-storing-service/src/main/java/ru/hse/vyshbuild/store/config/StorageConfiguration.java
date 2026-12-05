package ru.hse.vyshbuild.store.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hse.vyshbuild.store.storage.FileStorage;
import ru.hse.vyshbuild.store.storage.LocalFileStorage;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StorageProperties.class)
public class StorageConfiguration {
    @Bean
    public FileStorage fileStorage(StorageProperties properties) {
        return new LocalFileStorage(properties.root(), properties.maxFileSize().toBytes());
    }
}
