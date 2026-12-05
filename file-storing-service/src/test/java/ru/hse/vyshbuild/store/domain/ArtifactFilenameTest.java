package ru.hse.vyshbuild.store.domain;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ArtifactFilenameTest {
    @ParameterizedTest
    @ValueSource(strings = {"work.zip", "работа (финал).zip", "Main.java", "project.tar.gz", ".gitignore"})
    @DisplayName("Допустимое исходное имя сохраняется без скрытых преобразований")
    void acceptsSimpleFilenames(String filename) {
        assertThat(new ArtifactFilename(filename).value()).isEqualTo(filename);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ", ".", "..", "../work.zip", "..\\work.zip", "/tmp/work.zip",
            "folder/work.zip", "C:\\fakepath\\work.zip", "C:work.zip",
            "work\n.zip", "work\r.zip", "work\t.zip", "work\u0000.zip", "work\u007f.zip"
    })
    @DisplayName("Пустые имена, пути и управляющие символы запрещены")
    void rejectsUnsafeFilenames(String filename) {
        assertThatIllegalArgumentException().isThrownBy(() -> new ArtifactFilename(filename));
    }

    @Test
    @DisplayName("Ограничение длины имени совпадает с ограничением метаданных в БД")
    void limitsFilenameLength() {
        assertThat(new ArtifactFilename("a".repeat(255)).value()).hasSize(255);
        assertThatIllegalArgumentException().isThrownBy(() -> new ArtifactFilename("a".repeat(256)));
    }

    @Test
    @DisplayName("Нельзя обойти проверку имени, создавая сущность метаданных напрямую")
    void entityRejectsUnsafeFilename() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ArtifactEntity(
                "../work.zip", "application/zip", 10, Instant.parse("2026-12-05T12:00:00Z")
        ));
    }
}
