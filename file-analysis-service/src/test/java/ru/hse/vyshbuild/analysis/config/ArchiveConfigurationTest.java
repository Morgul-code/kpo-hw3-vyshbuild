package ru.hse.vyshbuild.analysis.config;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hse.vyshbuild.analysis.archive.ArchiveReader;
import ru.hse.vyshbuild.analysis.archive.SafeZipArchiveReader;

import static org.assertj.core.api.Assertions.assertThat;

class ArchiveConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(AnalysisConfiguration.class)
            .withPropertyValues(
                    "archive.temp-directory=./data/test-archives",
                    "archive.max-archive-size=1MB",
                    "archive.max-entry-size=512KB",
                    "archive.max-expanded-size=2MB",
                    "archive.max-entries=10",
                    "archive.max-path-length=128",
                    "archive.max-path-depth=8"
            );

    @Test
    @DisplayName("Spring связывает лимиты ZIP и создаёт безопасный reader")
    void bindsLimits() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(ArchiveReader.class);
            assertThat(context.getBean(ArchiveReader.class)).isInstanceOf(SafeZipArchiveReader.class);
            var limits = context.getBean(ArchiveLimits.class);
            assertThat(limits.maxArchiveSize().toBytes()).isEqualTo(1024 * 1024);
            assertThat(limits.maxEntrySize().toBytes()).isEqualTo(512 * 1024);
            assertThat(limits.maxExpandedSize().toBytes()).isEqualTo(2 * 1024 * 1024);
            assertThat(limits.maxEntries()).isEqualTo(10);
            assertThat(limits.maxPathLength()).isEqualTo(128);
            assertThat(limits.maxPathDepth()).isEqualTo(8);
        });
    }

    @ParameterizedTest
    @MethodSource("invalidLimits")
    @DisplayName("Некорректные лимиты не позволяют запустить приложение")
    void rejectsInvalidLimits(String property) {
        runner.withPropertyValues(property).run(context -> assertThat(context).hasFailed());
    }

    static Stream<Arguments> invalidLimits() {
        return Stream.of(
                Arguments.of("archive.temp-directory="),
                Arguments.of("archive.max-archive-size=0B"),
                Arguments.of("archive.max-entry-size=-1B"),
                Arguments.of("archive.max-expanded-size=0B"),
                Arguments.of("archive.max-entries=0"),
                Arguments.of("archive.max-path-length=-1"),
                Arguments.of("archive.max-path-depth=0"),
                Arguments.of("archive.max-archive-size=invalid")
        );
    }
}
