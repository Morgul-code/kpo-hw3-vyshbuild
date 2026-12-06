package ru.hse.vyshbuild.analysis.config;

import java.time.Clock;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hse.vyshbuild.analysis.archive.ArchiveReader;
import ru.hse.vyshbuild.analysis.archive.SafeZipArchiveReader;
import ru.hse.vyshbuild.analysis.rules.BuildDescriptorRule;
import ru.hse.vyshbuild.analysis.rules.JavaSourcesRule;
import ru.hse.vyshbuild.analysis.rules.ProjectRootRule;
import ru.hse.vyshbuild.analysis.rules.SourceLayoutRule;
import ru.hse.vyshbuild.analysis.service.JavaBuildAnalyzer;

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

    @Bean
    public JavaBuildAnalyzer javaBuildAnalyzer(ArchiveReader reader) {
        return new JavaBuildAnalyzer(reader, List.of(
                new ProjectRootRule(),
                new BuildDescriptorRule(),
                new JavaSourcesRule(),
                new SourceLayoutRule()
        ));
    }
}
