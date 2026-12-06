package ru.hse.vyshbuild.gateway.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.AssignmentSummaryResponse;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.RemoteService;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;
import ru.hse.vyshbuild.gateway.client.StoreClient;
import ru.hse.vyshbuild.gateway.domain.SubmissionEntity;
import ru.hse.vyshbuild.gateway.repository.SubmissionRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.datasource.url=jdbc:h2:mem:report-query-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"
)
@ActiveProfiles("test")
class ReportQueryServiceTest {
    private static final String ASSIGNMENT = "ДЗ-3";
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00Z");
    @Autowired
    private ReportQueryService service;
    @Autowired
    private SubmissionRegistry registry;
    @Autowired
    private SubmissionRepository repository;
    @Autowired
    private PlatformTransactionManager transactions;
    @MockitoBean
    private AnalysisClient analysis;
    @MockitoBean
    private StoreClient store;
    @MockitoBean
    private Clock clock;
    private long sequence;

    @BeforeEach
    void fixClock() {
        when(clock.instant()).thenAnswer(ignored -> TIME.plusSeconds(sequence++));
    }

    @AfterEach
    void cleanUp() {
        try {
            verifyNoInteractions(store);
            verify(analysis, never()).analyze(any());
        } finally {
            repository.deleteAll();
        }
    }

    @ParameterizedTest
    @EnumSource(BuildStatus.class)
    void readsPinnedReportWithoutTransactionOrWrites(BuildStatus status) {
        var entry = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, status);
        var versions = versions();
        when(analysis.report(entry.report().reportId())).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return entry.report();
        });

        assertThat(service.report(entry.submission().submissionId())).isEqualTo(entry.report());
        assertThat(versions()).isEqualTo(versions);
        verify(analysis, times(1)).report(entry.report().reportId());
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"RECEIVED", "STORED", "ANALYZING", "ERROR"})
    void doesNotReadOrRecoverUnfinishedSubmission(SubmissionStatus status) {
        var entry = seed(ASSIGNMENT, status, BuildStatus.PASSED);
        var versions = versions();

        var error = assertThrows(SubmissionConflictException.class, () -> service.report(entry.submission().submissionId()));

        assertThat(error.getReason()).isEqualTo(SubmissionConflictException.Reason.REPORT_NOT_READY);
        assertThat(error.getSubmissionId()).isEqualTo(entry.submission().submissionId());
        assertThat(versions()).isEqualTo(versions);
        verifyNoInteractions(analysis);
    }

    @Test
    void unknownSubmissionIsNotFoundBeforeCallingAnalyze() {
        assertThrows(SubmissionNotFoundException.class, () -> service.report(UUID.randomUUID()));
        verifyNoInteractions(analysis);
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {
            "DEPENDENCY_UNAVAILABLE", "DEPENDENCY_TIMEOUT", "DEPENDENCY_BAD_RESPONSE", "SERVICE_BUSY", "NOT_FOUND"
    })
    void preservesCompletedStateOnReadFailure(ErrorCode remoteCode) {
        var entry = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        var versions = versions();
        when(analysis.report(entry.report().reportId())).thenThrow(remote(remoteCode));

        var error = assertThrows(ReportQueryException.class, () -> service.report(entry.submission().submissionId()));

        assertThat(error.getCode()).isEqualTo(remoteCode == ErrorCode.NOT_FOUND
                ? ErrorCode.DEPENDENCY_BAD_RESPONSE : remoteCode);
        assertThat(error.getSubmissionId()).isEqualTo(entry.submission().submissionId());
        assertThat(versions()).isEqualTo(versions);
        assertThat(registry.get(entry.submission().submissionId()).status()).isEqualTo(SubmissionStatus.COMPLETED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"report", "submission", "artifact", "metadata"})
    void rejectsUnrelatedSingleReport(String mismatch) {
        var entry = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        when(analysis.report(entry.report().reportId())).thenReturn(changed(entry.report(), mismatch));
        var error = assertThrows(ReportQueryException.class, () -> service.report(entry.submission().submissionId()));
        assertThat(error.getCode()).isEqualTo(ErrorCode.DEPENDENCY_BAD_RESPONSE);
        assertThat(registry.get(entry.submission().submissionId())).isEqualTo(entry.submission());
    }

    @Test
    @DisplayName("Пакетная выдача сохраняет порядок реестра, все попытки и только закреплённые отчёты")
    void joinsOneBatchWithoutLeakingOrphansOrCompletingErrors() {
        var first = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        var pending = seed(ASSIGNMENT, SubmissionStatus.ANALYZING, BuildStatus.PASSED);
        var error = seed(ASSIGNMENT, SubmissionStatus.ERROR, BuildStatus.PASSED);
        var last = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.FAILED);
        var foreign = seed("other-assignment", SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        var orphan = new BuildReportResponse(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                new SubmissionMetadata("orphan-student", ASSIGNMENT), TIME, BuildStatus.PASSED, first.report().checks());
        var versions = versions();
        when(analysis.reportsByAssignment(ASSIGNMENT)).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(last.report(), error.report(), orphan, pending.report(), first.report());
        });

        var response = service.reports(ASSIGNMENT);

        assertThat(response.assignmentId()).isEqualTo(ASSIGNMENT);
        assertThat(response.submissions()).extracting(result -> result.submission().submissionId()).containsExactly(
                first.submission().submissionId(), pending.submission().submissionId(),
                error.submission().submissionId(), last.submission().submissionId());
        assertThat(response.submissions().getFirst().report()).isEqualTo(first.report());
        assertThat(response.submissions().get(1).report()).isNull();
        assertThat(response.submissions().get(2).report()).isNull();
        assertThat(response.submissions().getLast().report()).isEqualTo(last.report());
        assertThat(response.submissions()).noneSatisfy(result ->
                assertThat(result.submission().submissionId()).isEqualTo(foreign.submission().submissionId()));
        assertThat(versions()).isEqualTo(versions);
        verify(analysis, times(1)).reportsByAssignment(ASSIGNMENT);
        verify(analysis, never()).report(any());
        verify(analysis, never()).findBySubmission(any());
    }

    @Test
    @DisplayName("Сводка считает все попытки, различает технические ошибки и красные отчёты")
    void summarizesAllAttemptsWithConsistentCounters() {
        seed(ASSIGNMENT, SubmissionStatus.RECEIVED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.STORED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.ANALYZING, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.ERROR, BuildStatus.PASSED);
        var pass = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        var repeat = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        var fail = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.FAILED);
        seed("other", SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        when(analysis.reportsByAssignment(ASSIGNMENT)).thenReturn(List.of(fail.report(), repeat.report(), pass.report()));

        var summary = service.summary(ASSIGNMENT);

        assertThat(summary).isEqualTo(new AssignmentSummaryResponse(ASSIGNMENT, 7, 3, 3, 1, 2, 1));
        assertThat(summary.totalSubmissions()).isEqualTo(
                summary.pendingSubmissions() + summary.completedSubmissions() + summary.erroredSubmissions());
        assertThat(summary.completedSubmissions()).isEqualTo(summary.successfulBuilds() + summary.failedBuilds());
        verify(analysis, times(1)).reportsByAssignment(ASSIGNMENT);
    }

    @Test
    @DisplayName("Конкурентное завершение не меняет уже прочитанный снимок реестра")
    void keepsSnapshotWhenAnotherSubmissionCompletesDuringHttp() {
        var completed = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        var pending = seed(ASSIGNMENT, SubmissionStatus.ANALYZING, BuildStatus.FAILED);
        when(analysis.reportsByAssignment(ASSIGNMENT)).thenAnswer(ignored -> {
            registry.complete(pending.submission().submissionId(), pending.report().reportId());
            return List.of(pending.report(), completed.report());
        });

        var result = service.reports(ASSIGNMENT);

        assertThat(result.submissions().getLast().submission().status()).isEqualTo(SubmissionStatus.ANALYZING);
        assertThat(result.submissions().getLast().report()).isNull();
        assertThat(registry.get(pending.submission().submissionId()).status()).isEqualTo(SubmissionStatus.COMPLETED);
    }

    @Test
    void unexpectedReadFailureIsInternalErrorWithoutDowngradingSubmission() {
        var entry = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        when(analysis.report(entry.report().reportId())).thenThrow(new IllegalStateException("private diagnostic"));

        var error = assertThrows(ReportQueryException.class, () -> service.report(entry.submission().submissionId()));

        assertThat(error.getCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(registry.get(entry.submission().submissionId())).isEqualTo(entry.submission());
    }

    @Test
    void emptyAssignmentDoesNotDependOnAnalyzeAvailability() {
        assertThat(service.reports(ASSIGNMENT).submissions()).isEmpty();
        assertThat(service.summary(ASSIGNMENT)).isEqualTo(new AssignmentSummaryResponse(ASSIGNMENT, 0, 0, 0, 0, 0, 0));
        verifyNoInteractions(analysis);
    }

    @Test
    void unfinishedAssignmentDoesNotRequireAnalyze() {
        seed(ASSIGNMENT, SubmissionStatus.RECEIVED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.STORED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.ANALYZING, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.ERROR, BuildStatus.PASSED);

        assertThat(service.reports(ASSIGNMENT).submissions()).hasSize(4).allSatisfy(result -> assertThat(result.report()).isNull());
        assertThat(service.summary(ASSIGNMENT)).isEqualTo(new AssignmentSummaryResponse(ASSIGNMENT, 4, 3, 0, 1, 0, 0));
        verifyNoInteractions(analysis);
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {
            "DEPENDENCY_UNAVAILABLE", "DEPENDENCY_TIMEOUT", "DEPENDENCY_BAD_RESPONSE", "NOT_FOUND"
    })
    void doesNotReturnMisleadingPartialSummaryOnBatchFailure(ErrorCode remoteCode) {
        seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.ERROR, BuildStatus.PASSED);
        var versions = versions();
        when(analysis.reportsByAssignment(ASSIGNMENT)).thenThrow(remote(remoteCode));

        var error = assertThrows(ReportQueryException.class, () -> service.summary(ASSIGNMENT));

        assertThat(error.getCode()).isEqualTo(remoteCode == ErrorCode.NOT_FOUND
                ? ErrorCode.DEPENDENCY_BAD_RESPONSE : remoteCode);
        assertThat(error.getSubmissionId()).isNull();
        assertThat(versions()).isEqualTo(versions);
    }

    @Test
    void missingPinnedReportIsBadResponseNotZeroSuccessfulBuilds() {
        seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        when(analysis.reportsByAssignment(ASSIGNMENT)).thenReturn(List.of());
        var error = assertThrows(ReportQueryException.class, () -> service.summary(ASSIGNMENT));
        assertThat(error.getCode()).isEqualTo(ErrorCode.DEPENDENCY_BAD_RESPONSE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"report", "artifact", "metadata"})
    void rejectsMismatchedPinnedBatchReport(String mismatch) {
        var entry = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        when(analysis.reportsByAssignment(ASSIGNMENT)).thenReturn(List.of(changed(entry.report(), mismatch)));
        var error = assertThrows(ReportQueryException.class, () -> service.reports(ASSIGNMENT));
        assertThat(error.getCode()).isEqualTo(ErrorCode.DEPENDENCY_BAD_RESPONSE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate-report", "duplicate-submission", "other-assignment"})
    void rejectsInconsistentBatch(String kind) {
        var first = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        var second = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.FAILED);
        var report = new BuildReportResponse(
                kind.equals("duplicate-report") ? first.report().reportId() : second.report().reportId(),
                kind.equals("duplicate-submission") ? first.report().submissionId() : second.report().submissionId(),
                second.report().artifactId(),
                kind.equals("other-assignment") ? new SubmissionMetadata("student", "other") : second.report().metadata(),
                TIME, BuildStatus.FAILED, second.report().checks());
        when(analysis.reportsByAssignment(ASSIGNMENT)).thenReturn(List.of(first.report(), report));
        var error = assertThrows(ReportQueryException.class, () -> service.reports(ASSIGNMENT));
        assertThat(error.getCode()).isEqualTo(ErrorCode.DEPENDENCY_BAD_RESPONSE);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", ".", "..", "a/b", "a\\b", "a;b", "hw\n3"})
    void validatesAssignmentBeforeHttpOrDatabaseQuery(String assignment) {
        assertThrows(InvalidSubmissionException.class, () -> service.reports(assignment));
        assertThrows(InvalidSubmissionException.class, () -> service.summary(assignment));
        verifyNoInteractions(analysis);
    }

    @Test
    void rejectsTooLongAssignment() {
        assertThrows(InvalidSubmissionException.class, () -> service.reports("a".repeat(129)));
        verifyNoInteractions(analysis);
    }

    @Test
    void rejectsOuterTransactionForAllQueries() {
        var transaction = new TransactionTemplate(transactions);
        var queries = new ArrayList<Runnable>(List.of(
                () -> service.report(UUID.randomUUID()), () -> service.reports(ASSIGNMENT), () -> service.summary(ASSIGNMENT)));
        queries.forEach(query -> assertThatThrownBy(() -> transaction.executeWithoutResult(ignored -> query.run()))
                .isInstanceOf(IllegalTransactionStateException.class));
        verifyNoInteractions(analysis);
    }

    private Entry seed(String assignment, SubmissionStatus status, BuildStatus buildStatus) {
        var submission = registry.register(new SubmissionMetadata("same-student", assignment));
        if (status == SubmissionStatus.RECEIVED) {
            return new Entry(submission, null);
        }
        registry.markStored(submission.submissionId(), UUID.randomUUID());
        var stored = registry.get(submission.submissionId());
        var report = new BuildReportResponse(UUID.randomUUID(), stored.submissionId(), stored.artifactId(), stored.metadata(),
                TIME, buildStatus, List.of(new CheckResult("ZIP_VALID",
                buildStatus == BuildStatus.PASSED ? CheckStatus.PASSED : CheckStatus.FAILED, "ZIP")));
        if (status != SubmissionStatus.STORED) {
            registry.startAnalysis(submission.submissionId());
        }
        if (status == SubmissionStatus.COMPLETED) {
            registry.complete(submission.submissionId(), report.reportId());
        } else if (status == SubmissionStatus.ERROR) {
            registry.fail(submission.submissionId());
        }
        return new Entry(registry.get(submission.submissionId()), report);
    }

    private Map<UUID, Long> versions() {
        return repository.findAll().stream().collect(Collectors.toMap(SubmissionEntity::getId, SubmissionEntity::getVersion));
    }

    private static RemoteServiceException remote(ErrorCode code) {
        return new RemoteServiceException(RemoteService.ANALYSIS, code, false, new IllegalStateException("private details"));
    }

    private static BuildReportResponse changed(BuildReportResponse report, String field) {
        return new BuildReportResponse(field.equals("report") ? UUID.randomUUID() : report.reportId(),
                field.equals("submission") ? UUID.randomUUID() : report.submissionId(),
                field.equals("artifact") ? UUID.randomUUID() : report.artifactId(),
                field.equals("metadata") ? new SubmissionMetadata("other-student", ASSIGNMENT) : report.metadata(),
                report.completedAt(), report.status(), report.checks());
    }

    private record Entry(SubmissionResponse submission, BuildReportResponse report) {
    }
}
