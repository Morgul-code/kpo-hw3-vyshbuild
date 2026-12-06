package ru.hse.vyshbuild.analysis.archive;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.unit.DataSize;
import ru.hse.vyshbuild.analysis.config.ArchiveLimits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArchivePathsTest {
    private final ArchiveLimits limits = new ArchiveLimits(
            Path.of("unused"), DataSize.ofMegabytes(1), DataSize.ofMegabytes(1), DataSize.ofMegabytes(2), 100, 64, 3
    );

    @Test
    @DisplayName("Путь нормализуется в NFC, каталог теряет завершающий слеш")
    void canonicalizesNames() {
        assertThat(ArchivePaths.canonicalize("проект/src/", true, limits)).isEqualTo("проект/src");
        assertThat(ArchivePaths.canonicalize("e\u0301.java", false, limits)).isEqualTo("é.java");
        assertThat(ArchivePaths.canonicalize(".gitignore", false, limits)).isEqualTo(".gitignore");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ", "/", ".", "..", "../file", "src/../file", "./file", "src/./file", "src//file",
            "src///", "/tmp/file", "C:/file", "C:file", "..\\file", "src\\file", "//server/file",
            "src/ /file", "src/file\n", "src/file\u0000"
    })
    @DisplayName("Абсолютные пути, обход каталогов и неоднозначные сегменты запрещены")
    void rejectsUnsafeNames(String name) {
        assertThatThrownBy(() -> ArchivePaths.canonicalize(name, name != null && name.endsWith("/"), limits))
                .isInstanceOfSatisfying(ArchiveException.class, exception ->
                        assertThat(exception.getReason()).isEqualTo(ArchiveException.Reason.UNSAFE_PATH));
    }

    @Test
    @DisplayName("Глубина и длина пути ограничены, включая результат Unicode-нормализации")
    void limitsDepthAndLength() {
        assertLimit("a/b/c/d", limits);
        assertLimit("a".repeat(65), limits);
        var shortLimit = new ArchiveLimits(
                Path.of("unused"), DataSize.ofBytes(100), DataSize.ofBytes(100), DataSize.ofBytes(100), 10, 1, 3
        );
        assertLimit("\u0344", shortLimit);
    }

    private static void assertLimit(String name, ArchiveLimits limits) {
        assertThatThrownBy(() -> ArchivePaths.canonicalize(name, false, limits))
                .isInstanceOfSatisfying(ArchiveException.class, exception ->
                        assertThat(exception.getReason()).isEqualTo(ArchiveException.Reason.LIMIT_EXCEEDED));
    }
}
