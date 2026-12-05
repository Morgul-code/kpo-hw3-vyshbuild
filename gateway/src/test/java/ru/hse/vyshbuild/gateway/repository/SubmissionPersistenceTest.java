package ru.hse.vyshbuild.gateway.repository;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.gateway.GatewayApplication;
import ru.hse.vyshbuild.gateway.service.SubmissionRegistry;

import static org.assertj.core.api.Assertions.assertThat;

class SubmissionPersistenceTest {
    @TempDir
    private Path directory;

    @Test
    @DisplayName("Gateway сохраняет сдачу со ссылками после перезапуска, миграция выполняется один раз")
    void preservesSubmissionAcrossRestarts() {
        var database = directory.resolve("submissions");
        SubmissionResponse completed;
        try (var context = startApplication(database)) {
            var registry = context.getBean(SubmissionRegistry.class);
            var id = registry.register(new SubmissionMetadata("студент-1", "ДЗ-3")).submissionId();
            registry.markStored(id, UUID.randomUUID());
            registry.startAnalysis(id);
            completed = registry.complete(id, UUID.randomUUID());
        }

        assertThat(directory.resolve("submissions.mv.db")).exists();

        try (var context = startApplication(database)) {
            var registry = context.getBean(SubmissionRegistry.class);
            assertThat(registry.get(completed.submissionId())).isEqualTo(completed);
            assertThat(registry.listByAssignment("ДЗ-3")).containsExactly(completed);
            var migrations = context.getBean(JdbcTemplate.class).queryForObject("""
                    SELECT COUNT(*) FROM DATABASECHANGELOG
                    WHERE ID = '001-create-submissions' AND AUTHOR = 'vyshbuild'
                    """, Long.class);
            assertThat(migrations).isEqualTo(1L);
        }
    }

    private ConfigurableApplicationContext startApplication(Path database) {
        return new SpringApplicationBuilder(GatewayApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("test")
                .run("--spring.datasource.url=jdbc:h2:file:" + database + ";DB_CLOSE_ON_EXIT=FALSE");
    }
}
