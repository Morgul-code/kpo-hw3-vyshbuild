package ru.hse.vyshbuild.store.config;

import jakarta.servlet.MultipartConfigElement;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.unit.DataSize;
import ru.hse.vyshbuild.store.storage.FileStorage;
import ru.hse.vyshbuild.store.storage.LocalFileStorage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class StorageConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(StorageConfiguration.class);

    @Test
    @DisplayName("Spring связывает путь и человекочитаемый лимит с настройками хранилища")
    void bindsStorageProperties() {
        runner.withPropertyValues("storage.root=./data/test-artifacts", "storage.max-file-size=16KB")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(FileStorage.class);
                    assertThat(context.getBean(FileStorage.class)).isInstanceOf(LocalFileStorage.class);
                    var properties = context.getBean(StorageProperties.class);
                    assertThat(properties.root().normalize()).isEqualTo(Path.of("data/test-artifacts"));
                    assertThat(properties.maxFileSize().toBytes()).isEqualTo(16 * 1024);
                    var multipart = context.getBean(MultipartConfigElement.class);
                    assertThat(multipart.getMaxFileSize()).isEqualTo(16 * 1024);
                    assertThat(multipart.getMaxRequestSize()).isEqualTo(16 * 1024 + 1024 * 1024);
                    assertThat(multipart.getFileSizeThreshold()).isZero();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"0B", "-1B", "invalid"})
    @DisplayName("Приложение не стартует с нулевым, отрицательным или некорректным лимитом")
    void rejectsInvalidLimit(String limit) {
        runner.withPropertyValues("storage.root=./data/test-artifacts", "storage.max-file-size=" + limit)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("Без пути или лимита конфигурация не считается корректной")
    void requiresBothProperties() {
        runner.withPropertyValues("storage.root=./data/test-artifacts")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("storage.max-file-size=10MB")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("Пустой путь не превращается неявно в текущую рабочую папку")
    void rejectsEmptyPath() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new StorageProperties(Path.of(""), DataSize.ofMegabytes(10)));
    }
}
