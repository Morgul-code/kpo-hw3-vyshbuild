package ru.hse.vyshbuild.gateway.domain;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubmissionEntityTest {
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00.123456789Z");
    private static final UUID ARTIFACT_ID = UUID.randomUUID();
    private static final UUID REPORT_ID = UUID.randomUUID();

    @Test
    @DisplayName("Новая сдача имеет состояние RECEIVED и ещё не ссылается на артефакт или отчёт")
    void createsReceivedSubmission() {
        var submission = at(SubmissionStatus.RECEIVED);

        assertThat(submission.getId()).isNull();
        assertThat(submission.getStudentId()).isEqualTo("студент-1");
        assertThat(submission.getAssignmentId()).isEqualTo("ДЗ-3");
        assertThat(submission.getSubmittedAt()).isEqualTo(TIME);
        assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.RECEIVED);
        assertThat(submission.getArtifactId()).isNull();
        assertThat(submission.getReportId()).isNull();
        assertThat(submission.getVersion()).isZero();
    }

    @Test
    @DisplayName("Сдача проходит цепочку RECEIVED → STORED → ANALYZING → COMPLETED")
    void completesLifecycle() {
        var submission = at(SubmissionStatus.RECEIVED);
        submission.markStored(ARTIFACT_ID);
        assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.STORED);
        assertThat(submission.getArtifactId()).isEqualTo(ARTIFACT_ID);

        submission.startAnalysis();
        assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.ANALYZING);
        submission.complete(REPORT_ID);

        assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(submission.getArtifactId()).isEqualTo(ARTIFACT_ID);
        assertThat(submission.getReportId()).isEqualTo(REPORT_ID);
        assertThat(submission.getSubmittedAt()).isEqualTo(TIME);
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"STORED", "ANALYZING", "COMPLETED", "ERROR"})
    @DisplayName("Нельзя повторно сохранить или подменить артефакт уже обработанной сдачи")
    void rejectsInvalidStoreTransition(SubmissionStatus status) {
        var submission = at(status);
        var originalArtifact = submission.getArtifactId();

        assertThatThrownBy(() -> submission.markStored(UUID.randomUUID())).isInstanceOf(SubmissionStateException.class);
        assertThat(submission.getStatus()).isEqualTo(status);
        assertThat(submission.getArtifactId()).isEqualTo(originalArtifact);
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"RECEIVED", "ANALYZING", "COMPLETED", "ERROR"})
    @DisplayName("Начать анализ можно только из STORED")
    void rejectsInvalidAnalysisTransition(SubmissionStatus status) {
        var submission = at(status);

        assertThatThrownBy(submission::startAnalysis).isInstanceOf(SubmissionStateException.class);
        assertThat(submission.getStatus()).isEqualTo(status);
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"RECEIVED", "STORED", "COMPLETED", "ERROR"})
    @DisplayName("Завершить анализ можно только из ANALYZING")
    void rejectsInvalidCompletionTransition(SubmissionStatus status) {
        var submission = at(status);
        var originalReport = submission.getReportId();

        assertThatThrownBy(() -> submission.complete(UUID.randomUUID())).isInstanceOf(SubmissionStateException.class);
        assertThat(submission.getStatus()).isEqualTo(status);
        assertThat(submission.getReportId()).isEqualTo(originalReport);
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"RECEIVED", "STORED", "ANALYZING", "ERROR"})
    @DisplayName("Техническая ошибка сохраняет известный артефакт; повторный fail безопасен")
    void failsUnfinishedSubmission(SubmissionStatus status) {
        var submission = at(status);
        var artifactId = submission.getArtifactId();

        submission.fail();
        submission.fail();

        assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.ERROR);
        assertThat(submission.getArtifactId()).isEqualTo(artifactId);
        assertThat(submission.getReportId()).isNull();
    }

    @Test
    @DisplayName("Завершённый анализ нельзя заменить технической ошибкой")
    void doesNotDowngradeCompletedSubmission() {
        var submission = at(SubmissionStatus.COMPLETED);

        assertThatThrownBy(submission::fail).isInstanceOf(SubmissionStateException.class);
        assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(submission.getReportId()).isEqualTo(REPORT_ID);
    }

    @Test
    @DisplayName("Отсутствующий ID артефакта или отчёта не приводит к частичному переходу")
    void requiresReferencesBeforeTransition() {
        var received = at(SubmissionStatus.RECEIVED);
        assertThatNullPointerException().isThrownBy(() -> received.markStored(null));
        assertThat(received.getStatus()).isEqualTo(SubmissionStatus.RECEIVED);

        var analyzing = at(SubmissionStatus.ANALYZING);
        assertThatNullPointerException().isThrownBy(() -> analyzing.complete(null));
        assertThat(analyzing.getStatus()).isEqualTo(SubmissionStatus.ANALYZING);
        assertThat(analyzing.getReportId()).isNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    @DisplayName("Идентификаторы студента и задания обязательны")
    void rejectsBlankIdentifiers(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> new SubmissionEntity(value, "ДЗ-3", TIME));
        assertThatIllegalArgumentException().isThrownBy(() -> new SubmissionEntity("студент-1", value, TIME));
    }

    @Test
    @DisplayName("Идентификаторы ограничены 128 символами, время сдачи обязательно")
    void validatesLengthAndTime() {
        var submission = new SubmissionEntity("a".repeat(128), "b".repeat(128), TIME);
        assertThat(submission.getStudentId()).hasSize(128);
        assertThat(submission.getAssignmentId()).hasSize(128);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new SubmissionEntity("a".repeat(129), "ДЗ-3", TIME));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new SubmissionEntity("student-1", "a".repeat(129), TIME));
        assertThatNullPointerException().isThrownBy(() -> new SubmissionEntity("student-1", "ДЗ-3", null));
    }

    private static SubmissionEntity at(SubmissionStatus status) {
        var submission = new SubmissionEntity("студент-1", "ДЗ-3", TIME);
        if (status == SubmissionStatus.ERROR) {
            submission.fail();
            return submission;
        }
        if (status == SubmissionStatus.RECEIVED) {
            return submission;
        }
        submission.markStored(ARTIFACT_ID);
        if (status == SubmissionStatus.STORED) {
            return submission;
        }
        submission.startAnalysis();
        if (status == SubmissionStatus.COMPLETED) {
            submission.complete(REPORT_ID);
        }
        return submission;
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"STORED", "ANALYZING", "ERROR"})
    void resumesOnlyKnownArtifact(SubmissionStatus status) {
        var submission = recoverable(status);
        submission.resumeAnalysis();
        assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.ANALYZING);
        assertThat(submission.getArtifactId()).isEqualTo(ARTIFACT_ID);
        assertThat(submission.getReportId()).isNull();
        assertThat(submission.getSubmittedAt()).isEqualTo(TIME);
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"STORED", "ANALYZING", "ERROR"})
    void reconcilesReportWithoutReplacingArtifact(SubmissionStatus status) {
        var submission = recoverable(status);
        submission.reconcileReport(REPORT_ID);
        submission.reconcileReport(REPORT_ID);
        assertThat(submission.getStatus()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(submission.getArtifactId()).isEqualTo(ARTIFACT_ID);
        assertThat(submission.getReportId()).isEqualTo(REPORT_ID);
        assertThatThrownBy(() -> submission.reconcileReport(UUID.randomUUID()))
                .isInstanceOf(SubmissionStateException.class);
        assertThat(submission.getReportId()).isEqualTo(REPORT_ID);
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"RECEIVED", "ERROR", "COMPLETED"})
    void rejectsUnsafeResume(SubmissionStatus status) {
        var submission = at(status);
        assertThatThrownBy(submission::resumeAnalysis).isInstanceOf(SubmissionStateException.class);
        assertThat(submission.getStatus()).isEqualTo(status);
    }

    @Test
    void refusesToReconcileWithoutArtifactOrReport() {
        var received = at(SubmissionStatus.RECEIVED);
        assertThatThrownBy(() -> received.reconcileReport(REPORT_ID)).isInstanceOf(SubmissionStateException.class);
        var error = at(SubmissionStatus.ERROR);
        assertThatThrownBy(() -> error.reconcileReport(REPORT_ID)).isInstanceOf(SubmissionStateException.class);
        var stored = at(SubmissionStatus.STORED);
        assertThatNullPointerException().isThrownBy(() -> stored.reconcileReport(null));
        assertThat(stored.getStatus()).isEqualTo(SubmissionStatus.STORED);
    }

    private static SubmissionEntity recoverable(SubmissionStatus status) {
        var submission = at(status == SubmissionStatus.ERROR ? SubmissionStatus.ANALYZING : status);
        if (status == SubmissionStatus.ERROR) {
            submission.fail();
        }
        return submission;
    }
}
