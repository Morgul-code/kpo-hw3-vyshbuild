package ru.hse.vyshbuild.analysis.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BuildReportEntityTest {
    private static final UUID SUBMISSION = UUID.randomUUID();
    private static final UUID ARTIFACT = UUID.randomUUID();
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00.123456789Z");

    @ParameterizedTest
    @MethodSource("checkCombinations")
    @DisplayName("Итог определяется проверками; полностью пропущенный анализ не считается успешным")
    void derivesStatus(List<ReportCheck> checks, BuildStatus expected) {
        var report = report(checks);

        assertThat(report.getStatus()).isEqualTo(expected);
        assertThat(report.getSubmissionId()).isEqualTo(SUBMISSION);
        assertThat(report.getArtifactId()).isEqualTo(ARTIFACT);
        assertThat(report.getStudentId()).isEqualTo("студент-1");
        assertThat(report.getAssignmentId()).isEqualTo("ДЗ-3");
        assertThat(report.getCompletedAt()).isEqualTo(TIME);
        assertThat(report.getId()).isNull();
    }

    static Stream<Arguments> checkCombinations() {
        return Stream.of(
                Arguments.of(List.of(check("A", CheckStatus.PASSED)), BuildStatus.PASSED),
                Arguments.of(List.of(check("A", CheckStatus.PASSED), check("B", CheckStatus.SKIPPED)), BuildStatus.PASSED),
                Arguments.of(List.of(check("A", CheckStatus.FAILED)), BuildStatus.FAILED),
                Arguments.of(List.of(check("A", CheckStatus.PASSED), check("B", CheckStatus.FAILED)), BuildStatus.FAILED),
                Arguments.of(List.of(check("A", CheckStatus.SKIPPED)), BuildStatus.FAILED)
        );
    }

    @Test
    @DisplayName("Список проверок обязателен, не пуст, не содержит null или повторных кодов")
    void validatesCheckList() {
        assertThatNullPointerException().isThrownBy(() -> report(null));
        assertThatNullPointerException().isThrownBy(() -> report(Collections.singletonList(null)));
        assertThatIllegalArgumentException().isThrownBy(() -> report(List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> report(List.of(
                check("SAME", CheckStatus.PASSED), check("SAME", CheckStatus.FAILED)
        )));
    }

    @Test
    @DisplayName("Изменение исходного списка не меняет отчёт, порядок проверок сохраняется")
    void protectsCheckList() {
        var source = new ArrayList<>(List.of(check("Z_RULE", CheckStatus.PASSED), check("A_RULE", CheckStatus.SKIPPED)));
        var report = report(source);

        source.clear();

        assertThat(report.getChecks()).extracting(ReportCheck::getCode).containsExactly("Z_RULE", "A_RULE");
        assertThatThrownBy(() -> report.getChecks().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(report.getStatus()).isEqualTo(BuildStatus.PASSED);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    @DisplayName("Метаданные студента и задания обязательны")
    void requiresMetadata(String value) {
        var checks = List.of(check("A", CheckStatus.PASSED));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new BuildReportEntity(SUBMISSION, ARTIFACT, value, "ДЗ-3", TIME, checks));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new BuildReportEntity(SUBMISSION, ARTIFACT, "student-1", value, TIME, checks));
    }

    @Test
    @DisplayName("Лимиты метаданных совпадают с контрактом; ссылки и время обязательны")
    void validatesMetadataLimitsAndReferences() {
        var checks = List.of(check("A", CheckStatus.PASSED));
        var report = new BuildReportEntity(SUBMISSION, ARTIFACT, "a".repeat(128), "b".repeat(128), TIME, checks);
        assertThat(report.getStudentId()).hasSize(128);
        assertThat(report.getAssignmentId()).hasSize(128);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new BuildReportEntity(SUBMISSION, ARTIFACT, "a".repeat(129), "ДЗ-3", TIME, checks));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new BuildReportEntity(SUBMISSION, ARTIFACT, "student-1", "b".repeat(129), TIME, checks));
        assertThatNullPointerException()
                .isThrownBy(() -> new BuildReportEntity(null, ARTIFACT, "student-1", "ДЗ-3", TIME, checks));
        assertThatNullPointerException()
                .isThrownBy(() -> new BuildReportEntity(SUBMISSION, null, "student-1", "ДЗ-3", TIME, checks));
        assertThatNullPointerException()
                .isThrownBy(() -> new BuildReportEntity(SUBMISSION, ARTIFACT, "student-1", "ДЗ-3", null, checks));
    }

    private static BuildReportEntity report(List<ReportCheck> checks) {
        return new BuildReportEntity(SUBMISSION, ARTIFACT, "студент-1", "ДЗ-3", TIME, checks);
    }

    private static ReportCheck check(String code, CheckStatus status) {
        return new ReportCheck(code, status, "Пояснение проверки");
    }
}
