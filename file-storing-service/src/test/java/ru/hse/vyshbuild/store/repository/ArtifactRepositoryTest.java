package ru.hse.vyshbuild.store.repository;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshbuild.store.domain.ArtifactEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
class ArtifactRepositoryTest {
    private static final Instant TIMESTAMP = Instant.parse("2026-12-05T12:00:00.123456789Z");
    private static final String INSERT = """
            INSERT INTO artifacts (id, original_filename, content_type, size_bytes, stored_at)
            VALUES (?, ?, ?, ?, ?)
            """;

    @Autowired
    private ArtifactRepository repository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Метаданные читаются из созданной миграцией таблицы без потери точности")
    void savesAndLoadsArtifact() {
        var saved = repository.saveAndFlush(
                new ArtifactEntity("работа.zip", "application/zip", 3_000_000_000L, TIMESTAMP)
        );
        var id = saved.getId();
        assertThat(id).isNotNull();
        entityManager.clear();

        var loaded = repository.findById(id).orElseThrow();

        assertThat(loaded.getId()).isEqualTo(id);
        assertThat(loaded.getOriginalFilename()).isEqualTo("работа.zip");
        assertThat(loaded.getContentType()).isEqualTo("application/zip");
        assertThat(loaded.getSize()).isEqualTo(3_000_000_000L);
        assertThat(loaded.getStoredAt()).isEqualTo(TIMESTAMP);
    }

    @Test
    @DisplayName("Поиск неизвестного артефакта возвращает пустой Optional")
    void returnsEmptyForUnknownArtifact() {
        assertThat(repository.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    @DisplayName("Одинаковые исходные имена файлов не конфликтуют: идентификаторы разные")
    void allowsDuplicateOriginalFilenames() {
        var first = repository.saveAndFlush(new ArtifactEntity("work.zip", "application/zip", 10, TIMESTAMP));
        var second = repository.saveAndFlush(new ArtifactEntity("work.zip", "application/zip", 20, TIMESTAMP));

        assertThat(first.getId()).isNotEqualTo(second.getId());
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("Первичный ключ запрещает повторный UUID даже при записи напрямую в БД")
    void rejectsDuplicateId() {
        var saved = repository.saveAndFlush(new ArtifactEntity("work.zip", "application/zip", 10, TIMESTAMP));

        assertThatThrownBy(() -> jdbcTemplate.update(
                INSERT, saved.getId(), "other.zip", "application/zip", 20L, TIMESTAMP.atOffset(ZoneOffset.UTC)
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @MethodSource("invalidRows")
    @DisplayName("Ограничения миграции защищают БД даже при обходе Java-модели")
    void rejectsInvalidDatabaseRows(
            UUID id, String filename, String contentType, Long size, OffsetDateTime storedAt
    ) {
        assertThatThrownBy(() -> jdbcTemplate.update(INSERT, id, filename, contentType, size, storedAt))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    static Stream<Arguments> invalidRows() {
        var id = UUID.randomUUID();
        var time = TIMESTAMP.atOffset(ZoneOffset.UTC);
        return Stream.of(
                Arguments.of(null, "work.zip", "application/zip", 10L, time),
                Arguments.of(id, null, "application/zip", 10L, time),
                Arguments.of(id, "   ", "application/zip", 10L, time),
                Arguments.of(id, "a".repeat(256), "application/zip", 10L, time),
                Arguments.of(id, "work.zip", null, 10L, time),
                Arguments.of(id, "work.zip", "   ", 10L, time),
                Arguments.of(id, "work.zip", "a".repeat(256), 10L, time),
                Arguments.of(id, "work.zip", "application/zip", null, time),
                Arguments.of(id, "work.zip", "application/zip", -1L, time),
                Arguments.of(id, "work.zip", "application/zip", 10L, null)
        );
    }
}
