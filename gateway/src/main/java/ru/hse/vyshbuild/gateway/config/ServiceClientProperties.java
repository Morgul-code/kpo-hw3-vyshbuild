package ru.hse.vyshbuild.gateway.config;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties(prefix = "clients")
public record ServiceClientProperties(
        Endpoint store,
        Endpoint analysis,
        DataSize maxUploadSize,
        DataSize maxDownloadSize,
        DataSize maxJsonSize
) {
    public ServiceClientProperties {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(analysis, "analysis");
        requireSize(maxUploadSize, "maxUploadSize");
        requireSize(maxDownloadSize, "maxDownloadSize");
        requireSize(maxJsonSize, "maxJsonSize");
        if (maxJsonSize.toBytes() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("JSON response limit is too large");
        }
    }

    public record Endpoint(
            URI baseUrl,
            Duration connectTimeout,
            Duration readTimeout,
            Duration writeTimeout,
            Duration callTimeout
    ) {
        public Endpoint {
            Objects.requireNonNull(baseUrl, "baseUrl");
            if (!("http".equalsIgnoreCase(baseUrl.getScheme()) || "https".equalsIgnoreCase(baseUrl.getScheme()))
                    || baseUrl.getHost() == null || baseUrl.getUserInfo() != null
                    || baseUrl.getQuery() != null || baseUrl.getFragment() != null
                    || baseUrl.getPort() == 0 || baseUrl.getPort() > 65535) {
                throw new IllegalArgumentException("Service URL must be an HTTP(S) URL without credentials, query or fragment");
            }
            requireTimeout(connectTimeout);
            requireTimeout(readTimeout);
            requireTimeout(writeTimeout);
            requireTimeout(callTimeout);
        }

        private static void requireTimeout(Duration duration) {
            long millis = Objects.requireNonNull(duration, "timeout").toMillis();
            if (millis < 1 || millis > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Timeout must be between 1 ms and " + Integer.MAX_VALUE + " ms");
            }
        }
    }

    private static void requireSize(DataSize size, String field) {
        if (Objects.requireNonNull(size, field).toBytes() <= 0) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }
}
