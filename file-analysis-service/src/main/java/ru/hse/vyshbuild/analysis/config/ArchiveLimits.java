package ru.hse.vyshbuild.analysis.config;

import java.nio.file.Path;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties(prefix = "archive")
public record ArchiveLimits(
        Path tempDirectory,
        DataSize maxArchiveSize,
        DataSize maxEntrySize,
        DataSize maxExpandedSize,
        int maxEntries,
        int maxPathLength,
        int maxPathDepth
) {
    public ArchiveLimits {
        Objects.requireNonNull(tempDirectory, "tempDirectory");
        if (tempDirectory.toString().isBlank()) {
            throw new IllegalArgumentException("Temporary archive directory must not be blank");
        }
        requirePositive(maxArchiveSize, "maxArchiveSize");
        requirePositive(maxEntrySize, "maxEntrySize");
        requirePositive(maxExpandedSize, "maxExpandedSize");
        if (maxEntries <= 0 || maxPathLength <= 0 || maxPathDepth <= 0) {
            throw new IllegalArgumentException("Entry count, path length and depth limits must be positive");
        }
    }

    private static void requirePositive(DataSize size, String field) {
        if (Objects.requireNonNull(size, field).toBytes() <= 0) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }
}
