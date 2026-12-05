package ru.hse.vyshbuild.contracts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.error.FieldViolation;
import ru.hse.vyshbuild.contracts.report.AssignmentReportsResponse;
import ru.hse.vyshbuild.contracts.report.AssignmentSummaryResponse;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionResult;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonContractTest {
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final UUID submissionId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private final UUID artifactId = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private final UUID reportId = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private final Instant timestamp = Instant.parse("2026-12-05T12:00:00Z");
    private final SubmissionMetadata metadata = new SubmissionMetadata("student-1", "ДЗ-3");

    @Test
    @DisplayName("Запрос анализа сохраняет UUID и вложенные метаданные при обмене JSON")
    void analysisRequestRoundTrips() {
        var request = new AnalysisRequest(submissionId, artifactId, metadata);

        assertThat(mapper.readValue(mapper.writeValueAsString(request), AnalysisRequest.class))
                .isEqualTo(request);
    }

    @Test
    @DisplayName("Метаданные артефакта сохраняют имя, размер в байтах и время")
    void artifactRoundTrips() {
        var artifact = new ArtifactResponse(artifactId, "работа.zip", "application/zip", 1024, timestamp);

        assertThat(mapper.readValue(mapper.writeValueAsString(artifact), ArtifactResponse.class))
                .isEqualTo(artifact);
    }

    @ParameterizedTest
    @EnumSource(BuildStatus.class)
    @DisplayName("Флаг successful вычисляется из статуса отчёта и передаётся в JSON")
    void reportSuccessMatchesStatus(BuildStatus status) {
        var report = report(status);
        var json = mapper.writeValueAsString(report);

        assertThat(report.successful()).isEqualTo(status == BuildStatus.PASSED);
        assertThat(mapper.readTree(json).get("successful").booleanValue())
                .isEqualTo(status == BuildStatus.PASSED);
        assertThat(mapper.readValue(json, BuildReportResponse.class)).isEqualTo(report);
    }

    @Test
    @DisplayName("Отрицательная проверка возвращается как завершённая сдача, а не техническая ошибка")
    void failedBuildIsCompletedSubmission() {
        var submission = new SubmissionResponse(
                submissionId, metadata, timestamp, SubmissionStatus.COMPLETED, artifactId, reportId
        );
        var result = new SubmissionResult(submission, report(BuildStatus.FAILED));

        var json = mapper.readTree(mapper.writeValueAsString(result));

        assertThat(json.get("submission").get("status").stringValue()).isEqualTo("COMPLETED");
        assertThat(json.get("report").get("status").stringValue()).isEqualTo("FAILED");
        assertThat(json.get("report").get("successful").booleanValue()).isFalse();
    }

    @Test
    @DisplayName("Выдача по заданию включает сдачу с технической ошибкой и без отчёта")
    void assignmentIncludesSubmissionWithoutReport() {
        var submission = new SubmissionResponse(
                submissionId, metadata, timestamp, SubmissionStatus.ERROR, artifactId, null
        );
        var response = new AssignmentReportsResponse(
                "ДЗ-3", List.of(new SubmissionResult(submission, null))
        );

        assertThat(mapper.readValue(mapper.writeValueAsString(response), AssignmentReportsResponse.class))
                .isEqualTo(response);
        assertThat(response.submissions().getFirst().submission().status()).isEqualTo(SubmissionStatus.ERROR);
        assertThat(response.submissions().getFirst().report()).isNull();
    }

    @Test
    @DisplayName("Сводка различает ожидание, технические ошибки и результаты завершённых проверок")
    void assignmentSummaryRoundTrips() {
        var summary = new AssignmentSummaryResponse("ДЗ-3", 5, 1, 3, 1, 2, 1);

        assertThat(mapper.readValue(mapper.writeValueAsString(summary), AssignmentSummaryResponse.class))
                .isEqualTo(summary);
    }

    @ParameterizedTest
    @EnumSource(ErrorCode.class)
    @DisplayName("Формат ошибки содержит HTTP-статус, код, время, путь и идентификатор частичной сдачи")
    void errorStatusMatchesCode(ErrorCode code) {
        var error = new ApiError(
                code, "Не удалось выполнить запрос", timestamp, ApiPaths.SUBMISSIONS, submissionId, List.of()
        );
        var json = mapper.writeValueAsString(error);

        assertThat(mapper.readTree(json).get("status").intValue()).isEqualTo(code.httpStatus());
        assertThat(mapper.readValue(json, ApiError.class)).isEqualTo(error);
    }

    @Test
    @DisplayName("Ошибка валидации содержит имя поля и пояснение без исходного значения")
    void validationErrorContainsFieldViolations() {
        var error = new ApiError(
                ErrorCode.INVALID_REQUEST,
                "Проверьте метаданные сдачи",
                timestamp,
                ApiPaths.SUBMISSIONS,
                null,
                List.of(new FieldViolation("metadata.studentId", "не должно быть пустым"))
        );

        assertThat(error.status()).isEqualTo(400);
        assertThat(mapper.readValue(mapper.writeValueAsString(error), ApiError.class)).isEqualTo(error);
    }

    @Test
    @DisplayName("Отчёт защищён от изменения переданного списка проверок")
    void reportChecksAreImmutable() {
        var checks = new ArrayList<>(List.of(new CheckResult("JAVA_SOURCES", CheckStatus.PASSED, "Найдены исходники")));
        var report = new BuildReportResponse(
                reportId, submissionId, artifactId, metadata, timestamp, BuildStatus.PASSED, checks
        );

        checks.clear();

        assertThat(report.checks()).hasSize(1);
        assertThatThrownBy(() -> report.checks().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("Список сдач задания и список ошибок полей нельзя изменить после создания ответа")
    void responseListsAreImmutable() {
        var submissions = new ArrayList<SubmissionResult>();
        var violations = new ArrayList<FieldViolation>();
        var response = new AssignmentReportsResponse("ДЗ-3", submissions);
        var error = new ApiError(
                ErrorCode.INVALID_REQUEST, "Некорректный запрос", timestamp, ApiPaths.SUBMISSIONS, null, violations
        );

        submissions.add(new SubmissionResult(
                new SubmissionResponse(submissionId, metadata, timestamp, SubmissionStatus.RECEIVED, null, null),
                null
        ));
        violations.add(new FieldViolation("file", "обязательное поле"));

        assertThat(response.submissions()).isEmpty();
        assertThat(error.violations()).isEmpty();
        assertThatThrownBy(() -> response.submissions().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> error.violations().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    private BuildReportResponse report(BuildStatus status) {
        var check = new CheckResult(
                "JAVA_SOURCES",
                status == BuildStatus.PASSED ? CheckStatus.PASSED : CheckStatus.FAILED,
                status == BuildStatus.PASSED ? "Найдены Java-исходники" : "Java-исходники не найдены"
        );
        return new BuildReportResponse(
                reportId, submissionId, artifactId, metadata, timestamp, status, List.of(check)
        );
    }
}
