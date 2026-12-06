package ru.hse.vyshbuild.gateway.service;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.ArtifactUpload;
import ru.hse.vyshbuild.gateway.client.RemoteService;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;
import ru.hse.vyshbuild.gateway.client.StoreClient;
import ru.hse.vyshbuild.gateway.repository.SubmissionRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:submission-service-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                "clients.max-upload-size=4KB"
        }
)
@ActiveProfiles("test")
class SubmissionRecoveryTest {
    private static final SubmissionMetadata METADATA = new SubmissionMetadata("student-1", "hw-3");
    private static final UUID ARTIFACT_ID = UUID.randomUUID();

    @Autowired
    private SubmissionService service;
    @Autowired
    private SubmissionRegistry registry;
    @Autowired
    private SubmissionRepository repository;
    @Autowired
    private SubmissionOperationGuard operations;
    @MockitoBean
    private StoreClient store;
    @MockitoBean
    private AnalysisClient analysis;

    @AfterEach
    void cleanUp() {
        repository.deleteAll();
    }

    @ParameterizedTest
    @EnumSource(BuildStatus.class)
    @DisplayName("Потерянный ответ POST восстанавливается через GET без второго анализа")
    void reconcilesUncertainPostImmediately(BuildStatus status) {
        when(store.upload(any())).thenReturn(artifact());
        when(analysis.analyze(any())).thenThrow(remote(ErrorCode.DEPENDENCY_TIMEOUT, true));
        when(analysis.findBySubmission(any())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            UUID id = invocation.getArgument(0);
            assertThat(registry.get(id).status()).isEqualTo(SubmissionStatus.ANALYZING);
            return Optional.of(report(registry.get(id), status));
        });

        var result = service.submit(METADATA, upload(), 1);

        assertThat(result.submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(result.report().status()).isEqualTo(status);
        assertThat(registry.get(result.submission().submissionId()).reportId()).isEqualTo(result.report().reportId());
        assertThat(operations.isActive(result.submission().submissionId())).isFalse();
        verify(analysis, times(1)).analyze(any());
        verify(analysis, times(1)).findBySubmission(any());
        verify(store, times(1)).upload(any());
    }

    @Test
    @DisplayName("NOT_FOUND после неясного POST не разрешает автоматический повтор")
    void doesNotRepeatPostWhenReportIsNotYetVisible() {
        when(store.upload(any())).thenReturn(artifact());
        when(analysis.analyze(any())).thenThrow(remote(ErrorCode.DEPENDENCY_TIMEOUT, true));
        when(analysis.findBySubmission(any())).thenReturn(Optional.empty());

        var failure = assertThrows(SubmissionProcessingException.class, () -> service.submit(METADATA, upload(), 1));

        assertThat(failure.getCode()).isEqualTo(ErrorCode.DEPENDENCY_TIMEOUT);
        assertThat(registry.get(failure.getSubmissionId()).status()).isEqualTo(SubmissionStatus.ERROR);
        verify(analysis, times(1)).analyze(any());
        verify(analysis, times(1)).findBySubmission(any());
    }

    @Test
    void preservesOriginalFailureIfRecoveryLookupFails() {
        var original = remote(ErrorCode.DEPENDENCY_TIMEOUT, true);
        var lookup = remote(ErrorCode.DEPENDENCY_UNAVAILABLE, false);
        when(store.upload(any())).thenReturn(artifact());
        when(analysis.analyze(any())).thenThrow(original);
        when(analysis.findBySubmission(any())).thenThrow(lookup);

        var failure = assertThrows(SubmissionProcessingException.class, () -> service.submit(METADATA, upload(), 1));

        assertThat(failure.getCause()).isSameAs(original);
        assertThat(original.getSuppressed()).containsExactly(lookup);
        assertThat(failure.getCode()).isEqualTo(ErrorCode.DEPENDENCY_TIMEOUT);
        assertThat(operations.isActive(failure.getSubmissionId())).isFalse();
    }

    @Test
    @DisplayName("Известный отказ SERVICE_BUSY не запускает проверочный GET")
    void doesNotReconcileKnownRefusal() {
        when(store.upload(any())).thenReturn(artifact());
        when(analysis.analyze(any())).thenThrow(remote(ErrorCode.SERVICE_BUSY, false));
        var failure = assertThrows(SubmissionProcessingException.class, () -> service.submit(METADATA, upload(), 1));
        assertThat(failure.getCode()).isEqualTo(ErrorCode.SERVICE_BUSY);
        verify(analysis, never()).findBySubmission(any());
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"STORED", "ANALYZING", "ERROR"})
    @DisplayName("Сохранённый отчёт восстанавливает незавершённую сдачу без POST и Store")
    void attachesExistingReport(SubmissionStatus status) {
        var submission = seed(status);
        var report = report(submission, BuildStatus.PASSED);
        when(analysis.findBySubmission(submission.submissionId())).thenReturn(Optional.of(report));

        var result = service.retry(submission.submissionId());

        assertThat(result.submission().submissionId()).isEqualTo(submission.submissionId());
        assertThat(result.submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(result.submission().artifactId()).isEqualTo(ARTIFACT_ID);
        assertThat(result.submission().reportId()).isEqualTo(report.reportId());
        assertThat(result.report()).isEqualTo(report);
        assertThat(repository.count()).isEqualTo(1);
        verifyNoInteractions(store);
        verify(analysis, never()).analyze(any());
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"STORED", "ANALYZING", "ERROR"})
    @DisplayName("Явный retry после NOT_FOUND использует прежние ID и не загружает файл")
    void retriesAnalysisWithOriginalIdentifiers(SubmissionStatus status) {
        var submission = seed(status);
        when(analysis.findBySubmission(submission.submissionId())).thenReturn(Optional.empty());
        when(analysis.analyze(any())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            AnalysisRequest request = invocation.getArgument(0);
            assertThat(request.submissionId()).isEqualTo(submission.submissionId());
            assertThat(request.artifactId()).isEqualTo(ARTIFACT_ID);
            assertThat(request.metadata()).isEqualTo(METADATA);
            assertThat(registry.get(request.submissionId()).status()).isEqualTo(SubmissionStatus.ANALYZING);
            return report(submission, BuildStatus.FAILED);
        });

        var result = service.retry(submission.submissionId());

        assertThat(result.submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(result.report().successful()).isFalse();
        assertThat(repository.count()).isEqualTo(1);
        verifyNoInteractions(store);
        verify(analysis, times(1)).analyze(any());
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {
            "DEPENDENCY_TIMEOUT", "DEPENDENCY_UNAVAILABLE", "DEPENDENCY_BAD_RESPONSE"
    })
    @DisplayName("Ошибка проверочного GET запрещает POST и не теряет артефакт")
    void doesNotTreatLookupFailureAsAbsentReport(ErrorCode code) {
        var submission = seed(SubmissionStatus.ERROR);
        when(analysis.findBySubmission(submission.submissionId())).thenThrow(remote(code, false));

        var failure = assertThrows(SubmissionProcessingException.class, () -> service.retry(submission.submissionId()));

        assertThat(failure.getCode()).isEqualTo(code);
        assertThat(failure.getSubmissionId()).isEqualTo(submission.submissionId());
        assertThat(registry.get(submission.submissionId()).artifactId()).isEqualTo(ARTIFACT_ID);
        verify(analysis, never()).analyze(any());
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @ValueSource(strings = {"artifact", "metadata", "submission"})
    void rejectsUnrelatedRecoveredReport(String mismatch) {
        var submission = seed(SubmissionStatus.ERROR);
        var report = new BuildReportResponse(UUID.randomUUID(),
                mismatch.equals("submission") ? UUID.randomUUID() : submission.submissionId(),
                mismatch.equals("artifact") ? UUID.randomUUID() : ARTIFACT_ID,
                mismatch.equals("metadata") ? new SubmissionMetadata("other", "hw-3") : METADATA,
                Instant.now(), BuildStatus.PASSED, List.of(new CheckResult("ZIP_VALID", CheckStatus.PASSED, "ZIP")));
        when(analysis.findBySubmission(submission.submissionId())).thenReturn(Optional.of(report));

        var failure = assertThrows(SubmissionProcessingException.class, () -> service.retry(submission.submissionId()));

        assertThat(failure.getCode()).isEqualTo(ErrorCode.DEPENDENCY_BAD_RESPONSE);
        assertThat(registry.get(submission.submissionId()).reportId()).isNull();
        verify(analysis, never()).analyze(any());
    }

    @Test
    @DisplayName("Повторы COMPLETED только читают тот же отчёт и не изменяют версию")
    void reusesCompletedSubmission() {
        var submission = seed(SubmissionStatus.ANALYZING);
        var report = report(submission, BuildStatus.PASSED);
        registry.complete(submission.submissionId(), report.reportId());
        when(analysis.report(report.reportId())).thenReturn(report);
        long version = repository.findById(submission.submissionId()).orElseThrow().getVersion();

        var first = service.retry(submission.submissionId());
        var second = service.retry(submission.submissionId());

        assertThat(first).isEqualTo(second);
        assertThat(first.report()).isEqualTo(report);
        assertThat(repository.findById(submission.submissionId()).orElseThrow().getVersion()).isEqualTo(version);
        verify(analysis, times(2)).report(report.reportId());
        verify(analysis, never()).findBySubmission(any());
        verify(analysis, never()).analyze(any());
        verifyNoInteractions(store);
    }

    @Test
    void doesNotDowngradeCompletedSubmissionOnReadFailure() {
        var submission = seed(SubmissionStatus.ANALYZING);
        var reportId = UUID.randomUUID();
        registry.complete(submission.submissionId(), reportId);
        when(analysis.report(reportId)).thenThrow(remote(ErrorCode.DEPENDENCY_UNAVAILABLE, false));

        var failure = assertThrows(SubmissionProcessingException.class, () -> service.retry(submission.submissionId()));

        assertThat(failure.getCode()).isEqualTo(ErrorCode.DEPENDENCY_UNAVAILABLE);
        assertThat(registry.get(submission.submissionId()).status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(registry.get(submission.submissionId()).reportId()).isEqualTo(reportId);
    }

    @Test
    void doesNotReplaceCompletedReportWithAnotherId() {
        var submission = seed(SubmissionStatus.ANALYZING);
        var reportId = UUID.randomUUID();
        registry.complete(submission.submissionId(), reportId);
        when(analysis.report(reportId)).thenReturn(report(submission, BuildStatus.PASSED));

        var failure = assertThrows(SubmissionProcessingException.class, () -> service.retry(submission.submissionId()));

        assertThat(failure.getCode()).isEqualTo(ErrorCode.DEPENDENCY_BAD_RESPONSE);
        assertThat(registry.get(submission.submissionId()).status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(registry.get(submission.submissionId()).reportId()).isEqualTo(reportId);
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"RECEIVED", "ERROR"})
    void refusesToRetryWithoutArtifact(SubmissionStatus status) {
        var received = registry.register(METADATA);
        if (status == SubmissionStatus.ERROR) {
            registry.fail(received.submissionId());
        }
        var failure = assertThrows(SubmissionConflictException.class, () -> service.retry(received.submissionId()));
        assertThat(failure.getReason()).isEqualTo(SubmissionConflictException.Reason.ARTIFACT_UNKNOWN);
        assertThat(registry.get(received.submissionId()).status()).isEqualTo(status);
        verifyNoInteractions(store, analysis);
    }

    @Test
    void rejectsUnknownSubmission() {
        assertThrows(SubmissionNotFoundException.class, () -> service.retry(UUID.randomUUID()));
        verifyNoInteractions(store, analysis);
    }

    @Test
    @DisplayName("Два параллельных retry не запускают два POST и не портят состояние победителя")
    void rejectsConcurrentRetry() throws Exception {
        var submission = seed(SubmissionStatus.ERROR);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(analysis.findBySubmission(submission.submissionId())).thenAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return Optional.empty();
        });
        when(analysis.analyze(any())).thenReturn(report(submission, BuildStatus.PASSED));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var winner = executor.submit(() -> service.retry(submission.submissionId()));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                var failure = assertThrows(SubmissionConflictException.class, () -> service.retry(submission.submissionId()));
                assertThat(failure.getReason()).isEqualTo(SubmissionConflictException.Reason.IN_PROGRESS);
                assertThat(registry.get(submission.submissionId()).status()).isEqualTo(SubmissionStatus.ERROR);
            } finally {
                release.countDown();
            }
            assertThat(winner.get(5, TimeUnit.SECONDS).submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        }
        assertThat(operations.isActive(submission.submissionId())).isFalse();
        verify(analysis, times(1)).findBySubmission(any());
        verify(analysis, times(1)).analyze(any());
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @ValueSource(strings = {"store", "analysis"})
    @DisplayName("Retry не вмешивается в ещё выполняющуюся исходную сдачу")
    void rejectsRetryWhileOriginalRequestIsActive(String phase) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(store.upload(any())).thenAnswer(invocation -> {
            if (phase.equals("store")) {
                entered.countDown();
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return artifact();
        });
        when(analysis.analyze(any())).thenAnswer(invocation -> {
            AnalysisRequest request = invocation.getArgument(0);
            if (phase.equals("analysis")) {
                entered.countDown();
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return report(registry.get(request.submissionId()), BuildStatus.PASSED);
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var original = executor.submit(() -> service.submit(METADATA, upload(), 1));
            UUID id;
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                id = repository.findAll().getFirst().getId();
                var failure = assertThrows(SubmissionConflictException.class, () -> service.retry(id));
                assertThat(failure.getReason()).isEqualTo(SubmissionConflictException.Reason.IN_PROGRESS);
                assertThat(registry.get(id).status()).isEqualTo(phase.equals("store")
                        ? SubmissionStatus.RECEIVED : SubmissionStatus.ANALYZING);
            } finally {
                release.countDown();
            }
            assertThat(original.get(5, TimeUnit.SECONDS).submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        }
        verify(analysis, times(1)).analyze(any());
        verify(analysis, never()).findBySubmission(any());
    }

    private SubmissionResponse seed(SubmissionStatus status) {
        var received = registry.register(METADATA);
        registry.markStored(received.submissionId(), ARTIFACT_ID);
        if (status == SubmissionStatus.ANALYZING || status == SubmissionStatus.ERROR) {
            registry.startAnalysis(received.submissionId());
        }
        if (status == SubmissionStatus.ERROR) {
            registry.fail(received.submissionId());
        }
        return registry.get(received.submissionId());
    }

    private static RemoteServiceException remote(ErrorCode code, boolean unknown) {
        return new RemoteServiceException(RemoteService.ANALYSIS, code, unknown, null);
    }

    private static ArtifactUpload upload() {
        return new ArtifactUpload("work.zip", "application/zip", new ByteArrayInputStream(new byte[]{1}));
    }

    private static ArtifactResponse artifact() {
        return new ArtifactResponse(ARTIFACT_ID, "work.zip", "application/zip", 1, Instant.now());
    }

    private static BuildReportResponse report(SubmissionResponse submission, BuildStatus status) {
        return new BuildReportResponse(UUID.randomUUID(), submission.submissionId(), submission.artifactId(),
                submission.metadata(), Instant.now(), status, List.of(new CheckResult("ZIP_VALID",
                status == BuildStatus.PASSED ? CheckStatus.PASSED : CheckStatus.FAILED, "ZIP")));
    }
}
