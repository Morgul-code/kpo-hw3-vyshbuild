package ru.hse.vyshbuild.analysis.repository;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hse.vyshbuild.analysis.FileAnalysisApplication;
import ru.hse.vyshbuild.analysis.service.BuildReportRegistry;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;

import static org.assertj.core.api.Assertions.assertThat;

class BuildReportPersistenceTest {
    @TempDir
    private Path directory;

    @Test
    @DisplayName("После перезапуска сохраняются отчёт, порядок проверок и пояснения; миграция не повторяется")
    void preservesReportAcrossRestarts() {
        var database = directory.resolve("reports");
        var request = new AnalysisRequest(
                UUID.randomUUID(), UUID.randomUUID(), new SubmissionMetadata("студент-1", "ДЗ-3")
        );
        var checks = List.of(
                new CheckResult("ZIP_VALID", CheckStatus.PASSED, "Архив читается"),
                new CheckResult("JAVA_SOURCES", CheckStatus.FAILED, "Java-исходники не найдены\nПроверьте структуру проекта"),
                new CheckResult("BUILD_FILE", CheckStatus.SKIPPED, "Проверка пропущена")
        );
        BuildReportResponse report;
        try (var context = startApplication(database)) {
            report = context.getBean(BuildReportRegistry.class).create(request, checks);
        }

        assertThat(directory.resolve("reports.mv.db")).exists();

        try (var context = startApplication(database)) {
            var registry = context.getBean(BuildReportRegistry.class);
            assertThat(registry.get(report.reportId())).isEqualTo(report);
            assertThat(registry.getBySubmission(request.submissionId()).checks()).containsExactlyElementsOf(checks);
            assertThat(registry.listByAssignment("ДЗ-3")).containsExactly(report);
            var migrations = context.getBean(JdbcTemplate.class).queryForObject("""
                    SELECT COUNT(*) FROM DATABASECHANGELOG
                    WHERE ID = '001-create-build-reports' AND AUTHOR = 'vyshbuild'
                    """, Long.class);
            assertThat(migrations).isEqualTo(1L);
        }
    }

    private ConfigurableApplicationContext startApplication(Path database) {
        return new SpringApplicationBuilder(FileAnalysisApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("test")
                .run("--spring.datasource.url=jdbc:h2:file:" + database + ";DB_CLOSE_ON_EXIT=FALSE");
    }
}
