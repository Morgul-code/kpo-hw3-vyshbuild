package ru.hse.vyshbuild.store.repository;

import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hse.vyshbuild.store.FileStoringApplication;
import ru.hse.vyshbuild.store.domain.ArtifactEntity;

import static org.assertj.core.api.Assertions.assertThat;

class ArtifactPersistenceTest {
    @TempDir
    private Path directory;

    @Test
    @DisplayName("Файловая БД сохраняет метаданные после перезапуска, миграция не применяется повторно")
    void preservesMetadataAcrossRestarts() {
        var database = directory.resolve("metadata");
        var timestamp = Instant.parse("2026-12-05T12:00:00.123456789Z");
        UUID artifactId;

        try (var context = startApplication(database)) {
            var repository = context.getBean(ArtifactRepository.class);
            var saved = repository.saveAndFlush(new ArtifactEntity("работа.zip", "application/zip", 1024, timestamp));
            artifactId = saved.getId();
        }

        assertThat(directory.resolve("metadata.mv.db")).exists();

        try (var context = startApplication(database)) {
            var repository = context.getBean(ArtifactRepository.class);
            var loaded = repository.findById(artifactId).orElseThrow();

            assertThat(loaded.getOriginalFilename()).isEqualTo("работа.zip");
            assertThat(loaded.getContentType()).isEqualTo("application/zip");
            assertThat(loaded.getSize()).isEqualTo(1024);
            assertThat(loaded.getStoredAt()).isEqualTo(timestamp);
            assertThat(repository.count()).isEqualTo(1);

            var jdbcTemplate = context.getBean(JdbcTemplate.class);
            var migrationCount = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM DATABASECHANGELOG
                    WHERE ID = '001-create-artifacts' AND AUTHOR = 'vyshbuild'
                    """, Long.class);
            assertThat(migrationCount).isEqualTo(1L);
        }
    }

    private ConfigurableApplicationContext startApplication(Path database) {
        return new SpringApplicationBuilder(FileStoringApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("test")
                .run("--spring.datasource.url=jdbc:h2:file:" + database + ";DB_CLOSE_ON_EXIT=FALSE");
    }
}
