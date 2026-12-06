package ru.hse.vyshbuild.analysis.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hse.vyshbuild.analysis.repository.BuildReportRepository;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.datasource.url=jdbc:h2:mem:build-report-registry-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"
)
@ActiveProfiles("test")
class BuildReportRegistryTest {
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00.123456789Z");
    private static final List<CheckResult> CHECKS = List.of(
            new CheckResult("ZIP_VALID", CheckStatus.PASSED, "Архив читается"),
            new CheckResult("JAVA_SOURCES", CheckStatus.FAILED, "Java-исходники не найдены")
    );

    @Autowired
    private BuildReportRegistry registry;

    @Autowired
    private BuildReportRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager manager;

    @MockitoBean
    private Clock clock;

    @BeforeEach
    void fixTime() {
        when(clock.instant()).thenReturn(TIME);
    }

    @AfterEach
    void cleanUp() {
        repository.deleteAll();
    }

    @Test
    @DisplayName("Реестр создаёт отчёт и выдаёт одинаковые DTO по reportId и submissionId")
    void createsAndReadsReport() {
        var request = request("ДЗ-3");

        var response = registry.create(request, CHECKS);

        assertThat(response.reportId()).isNotNull();
        assertThat(response.submissionId()).isEqualTo(request.submissionId());
        assertThat(response.artifactId()).isEqualTo(request.artifactId());
        assertThat(response.metadata()).isEqualTo(request.metadata());
        assertThat(response.completedAt()).isEqualTo(TIME);
        assertThat(response.status()).isEqualTo(BuildStatus.FAILED);
        assertThat(response.successful()).isFalse();
        assertThat(response.checks()).containsExactlyElementsOf(CHECKS);
        assertThat(registry.get(response.reportId())).isEqualTo(response);
        assertThat(registry.getBySubmission(request.submissionId())).isEqualTo(response);
        assertThat(registry.findBySubmission(request.submissionId())).contains(response);
    }

    @Test
    @DisplayName("Запрос по заданию возвращает только его отчёты и неизменяемый список DTO")
    void listsAssignmentReports() {
        var first = registry.create(request("ДЗ-3"), CHECKS);
        registry.create(request("ДЗ-2"), CHECKS);
        var second = registry.create(request("ДЗ-3"), CHECKS);

        var responses = registry.listByAssignment("ДЗ-3");

        assertThat(responses).containsExactlyInAnyOrder(first, second);
        assertThat(registry.listByAssignment("unknown")).isEmpty();
        assertThatThrownBy(responses::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("Повторное создание не заменяет отчёт и не оставляет лишние проверки")
    void rejectsDuplicateReportWithoutChangingExistingData() {
        var request = request("ДЗ-3");
        var original = registry.create(request, CHECKS);

        assertThatThrownBy(() -> registry.create(request,
                List.of(new CheckResult("OTHER", CheckStatus.PASSED, "Другой результат"))))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(registry.getBySubmission(request.submissionId())).isEqualTo(original);
        assertThat(repository.count()).isEqualTo(1);
        assertThat(checkCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("Откат транзакции одновременно удаляет отчёт и все его проверки")
    void rollsBackWholeAggregate() {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            registry.create(request("ДЗ-3"), CHECKS);
            assertThat(repository.count()).isEqualTo(1);
            assertThat(checkCount()).isEqualTo(2);
            status.setRollbackOnly();
        });

        assertThat(repository.count()).isZero();
        assertThat(checkCount()).isZero();
    }

    @Test
    @DisplayName("Неизвестный отчёт даёт прикладное исключение, поиск для повторного запроса — пустой Optional")
    void handlesUnknownReport() {
        var id = UUID.randomUUID();

        assertThatThrownBy(() -> registry.get(id)).isInstanceOf(BuildReportNotFoundException.class);
        assertThatThrownBy(() -> registry.getBySubmission(id)).isInstanceOf(BuildReportNotFoundException.class);
        assertThat(registry.findBySubmission(id)).isEmpty();
    }

    @Test
    @DisplayName("Невалидные данные не сохраняют частичный отчёт")
    void rejectsInvalidInput() {
        assertThatIllegalArgumentException().isThrownBy(() -> registry.create(request("ДЗ-3"), List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> registry.create(
                new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), new SubmissionMetadata(" ", "ДЗ-3")), CHECKS
        ));
        assertThatIllegalArgumentException().isThrownBy(() -> registry.listByAssignment(" "));
        assertThat(repository.count()).isZero();
        assertThat(checkCount()).isZero();
    }

    private long checkCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM report_checks", Long.class);
    }

    private static AnalysisRequest request(String assignment) {
        return new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), new SubmissionMetadata("student-1", assignment));
    }
}
