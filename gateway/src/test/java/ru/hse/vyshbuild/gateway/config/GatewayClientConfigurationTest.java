package ru.hse.vyshbuild.gateway.config;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.StoreClient;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayClientConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(GatewayClientConfiguration.class)
            .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
            .withPropertyValues(
                    "clients.store.base-url=http://localhost:8081",
                    "clients.store.connect-timeout=200ms",
                    "clients.store.read-timeout=1s",
                    "clients.store.write-timeout=1s",
                    "clients.store.call-timeout=2s",
                    "clients.analysis.base-url=http://localhost:8082",
                    "clients.analysis.connect-timeout=200ms",
                    "clients.analysis.read-timeout=3s",
                    "clients.analysis.write-timeout=1s",
                    "clients.analysis.call-timeout=4s",
                    "clients.max-upload-size=1MB",
                    "clients.max-download-size=1MB",
                    "clients.max-json-size=256KB"
            );

    @Test
    @DisplayName("Spring создаёт независимые клиенты Store и Analyze с типизированными настройками")
    void createsClients() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(StoreClient.class).hasSingleBean(AnalysisClient.class);
            var properties = context.getBean(ServiceClientProperties.class);
            assertThat(properties.analysis().callTimeout().toMillis()).isEqualTo(4000);
            assertThat(properties.store().writeTimeout().toMillis()).isEqualTo(1000);
            assertThat(properties.maxUploadSize().toBytes()).isEqualTo(1024 * 1024);
            assertThat(properties.maxJsonSize().toBytes()).isEqualTo(256 * 1024);
        });
    }

    @ParameterizedTest
    @MethodSource("invalidSettings")
    @DisplayName("Небезопасные адреса, неограниченные тайм-ауты и неверные лимиты запрещены")
    void rejectsInvalidSettings(String property) {
        runner.withPropertyValues(property).run(context -> assertThat(context).hasFailed());
    }

    static Stream<Arguments> invalidSettings() {
        return Stream.of(
                Arguments.of("clients.store.base-url=file:///tmp/secret"),
                Arguments.of("clients.analysis.base-url=http://user:password@localhost"),
                Arguments.of("clients.store.base-url=http://localhost?other=true"),
                Arguments.of("clients.analysis.base-url=http://localhost#fragment"),
                Arguments.of("clients.store.base-url=http://localhost:0"),
                Arguments.of("clients.store.read-timeout=0ms"),
                Arguments.of("clients.store.write-timeout=-1ms"),
                Arguments.of("clients.analysis.call-timeout=1ns"),
                Arguments.of("clients.max-upload-size=0B"),
                Arguments.of("clients.max-download-size=-1B"),
                Arguments.of("clients.max-json-size=3GB")
        );
    }
}
