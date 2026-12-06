package ru.hse.vyshbuild.analysis.config;

import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hse.vyshbuild.analysis.archive.ArchiveReader;
import ru.hse.vyshbuild.analysis.archive.SafeZipArchiveReader;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ArchiveLimits.class)
public class AnalysisConfiguration {
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public ArchiveReader archiveReader(ArchiveLimits limits) {
        return new SafeZipArchiveReader(limits);
    }
}
