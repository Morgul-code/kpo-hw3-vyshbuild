package ru.hse.vyshbuild.store.config;

import java.nio.file.Path;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties(prefix = "storage")
public record StorageProperties(
        Path root,
        DataSize maxFileSize
) {
    public StorageProperties {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(maxFileSize, "maxFileSize");
        if (root.toString().isBlank()) {
            throw new IllegalArgumentException("Storage root must not be blank");
        }
        if (maxFileSize.toBytes() <= 0) {
            throw new IllegalArgumentException("Maximum file size must be positive");
        }
    }
}
