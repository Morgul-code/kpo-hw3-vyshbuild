package ru.hse.vyshbuild.store.domain;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class ArtifactEntityTest {
    private final Instant timestamp = Instant.parse("2026-12-05T12:00:00.123456789Z");

    @Test
    @DisplayName("Модель сохраняет метаданные, UUID назначается при сохранении в БД")
    void createsArtifactMetadata() {
        var artifact = new ArtifactEntity("работа.zip", "application/zip", 1024, timestamp);

        assertThat(artifact.getId()).isNull();
        assertThat(artifact.getOriginalFilename()).isEqualTo("работа.zip");
        assertThat(artifact.getContentType()).isEqualTo("application/zip");
        assertThat(artifact.getSize()).isEqualTo(1024);
        assertThat(artifact.getStoredAt()).isEqualTo(timestamp);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    @DisplayName("Имя файла не может отсутствовать или состоять из пробелов")
    void rejectsBlankFilename(String filename) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ArtifactEntity(filename, "application/zip", 1024, timestamp));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    @DisplayName("Тип содержимого не может отсутствовать или состоять из пробелов")
    void rejectsBlankContentType(String contentType) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ArtifactEntity("work.zip", contentType, 1024, timestamp));
    }

    @Test
    @DisplayName("Текстовые поля допускают 255 символов, но не 256")
    void enforcesTextLengthLimit() {
        var artifact = new ArtifactEntity("a".repeat(255), "b".repeat(255), 1024, timestamp);

        assertThat(artifact.getOriginalFilename()).hasSize(255);
        assertThat(artifact.getContentType()).hasSize(255);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ArtifactEntity("a".repeat(256), "application/zip", 1024, timestamp));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ArtifactEntity("work.zip", "a".repeat(256), 1024, timestamp));
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, Long.MIN_VALUE})
    @DisplayName("Размер файла не может быть отрицательным")
    void rejectsNegativeSize(long size) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ArtifactEntity("work.zip", "application/zip", size, timestamp));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 3_000_000_000L, Long.MAX_VALUE})
    @DisplayName("Размер хранится в байтах как long; ноль допустим для модели метаданных")
    void acceptsNonnegativeSize(long size) {
        var artifact = new ArtifactEntity("work.zip", "application/zip", size, timestamp);

        assertThat(artifact.getSize()).isEqualTo(size);
    }

    @Test
    @DisplayName("Время сохранения обязательно")
    void requiresStoredAt() {
        assertThatNullPointerException()
                .isThrownBy(() -> new ArtifactEntity("work.zip", "application/zip", 1024, null));
    }
}
