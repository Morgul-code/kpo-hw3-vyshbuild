package ru.hse.vyshbuild.analysis.config;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "clients.store")
public record StoreClientProperties(
        URI baseUrl,
        Duration connectTimeout,
        Duration readTimeout,
        Duration downloadTimeout
) {
    public StoreClientProperties {
        Objects.requireNonNull(baseUrl, "baseUrl");
        if (!("http".equalsIgnoreCase(baseUrl.getScheme()) || "https".equalsIgnoreCase(baseUrl.getScheme()))
                || baseUrl.getHost() == null || baseUrl.getUserInfo() != null
                || baseUrl.getQuery() != null || baseUrl.getFragment() != null
                || baseUrl.getPort() == 0 || baseUrl.getPort() > 65535) {
            throw new IllegalArgumentException("Store base URL must be an HTTP(S) URL without credentials, query or fragment");
        }
        requireTimeout(connectTimeout, "connectTimeout");
        requireTimeout(readTimeout, "readTimeout");
        requireTimeout(downloadTimeout, "downloadTimeout");
    }

    private static void requireTimeout(Duration duration, String field) {
        long milliseconds = Objects.requireNonNull(duration, field).toMillis();
        if (milliseconds < 1 || milliseconds > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " must be between 1 ms and " + Integer.MAX_VALUE + " ms");
        }
    }
}
