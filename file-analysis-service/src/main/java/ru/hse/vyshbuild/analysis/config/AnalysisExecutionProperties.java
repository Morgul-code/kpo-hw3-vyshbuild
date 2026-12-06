package ru.hse.vyshbuild.analysis.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "analysis")
public record AnalysisExecutionProperties(int maxConcurrent) {
    public AnalysisExecutionProperties {
        if (maxConcurrent <= 0) {
            throw new IllegalArgumentException("Maximum concurrent analysis count must be positive");
        }
    }
}
