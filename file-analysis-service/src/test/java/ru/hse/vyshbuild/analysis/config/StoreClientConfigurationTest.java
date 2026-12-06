package ru.hse.vyshbuild.analysis.config;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hse.vyshbuild.analysis.client.ArtifactSource;
import ru.hse.vyshbuild.analysis.client.HttpArtifactSource;

import static org.assertj.core.api.Assertions.assertThat;

class StoreClientConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(StoreClientConfiguration.class)
            .withPropertyValues(
                    "clients.store.base-url=http://localhost:8081",
                    "clients.store.connect-timeout=200ms",
                    "clients.store.read-timeout=1s",
                    "clients.store.download-timeout=3s",
                    "analysis.max-concurrent=2"
            );

    @Test
    @DisplayName("HTTP-клиент и ограничение параллелизма получают типизированные настройки")
    void bindsClientSettings() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(ArtifactSource.class);
            assertThat(context.getBean(ArtifactSource.class)).isInstanceOf(HttpArtifactSource.class);
            assertThat(context.getBean(StoreClientProperties.class).readTimeout().toMillis()).isEqualTo(1000);
            assertThat(context.getBean(AnalysisExecutionProperties.class).maxConcurrent()).isEqualTo(2);
        });
    }

    @ParameterizedTest
    @MethodSource("invalidSettings")
    @DisplayName("Небезопасный URL, бесконечные тайм-ауты и неверный параллелизм запрещены")
    void rejectsInvalidSettings(String property) {
        runner.withPropertyValues(property).run(context -> assertThat(context).hasFailed());
    }

    static Stream<Arguments> invalidSettings() {
        return Stream.of(
                Arguments.of("clients.store.base-url=file:///tmp/artifact"),
                Arguments.of("clients.store.base-url=http://user:password@localhost"),
                Arguments.of("clients.store.base-url=http://localhost?override=true"),
                Arguments.of("clients.store.base-url=http://localhost#fragment"),
                Arguments.of("clients.store.base-url=http://localhost:70000"),
                Arguments.of("clients.store.connect-timeout=0ms"),
                Arguments.of("clients.store.read-timeout=-1ms"),
                Arguments.of("clients.store.download-timeout=0ns"),
                Arguments.of("clients.store.read-timeout=1ns"),
                Arguments.of("analysis.max-concurrent=0")
        );
    }
}
