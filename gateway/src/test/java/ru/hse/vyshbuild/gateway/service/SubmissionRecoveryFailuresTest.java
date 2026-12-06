package ru.hse.vyshbuild.gateway.service;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SubmissionRecoveryFailuresTest {
    private static final UUID ID = UUID.randomUUID();
    private static final UUID ARTIFACT_ID = UUID.randomUUID();
    private static final UUID REPORT_ID = UUID.randomUUID();
    private static final SubmissionMetadata METADATA = new SubmissionMetadata("student", "hw-3");
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00Z");
    private final SubmissionRegistry registry = mock(SubmissionRegistry.class);
    private final StoreClient store = mock(StoreClient.class);
    private final AnalysisClient analysis = mock(AnalysisClient.class);
    private final SubmissionOperationGuard guard = new SubmissionOperationGuard();
    private final SubmissionService service = new SubmissionService(
            registry, mock(SubmissionValidator.class), store, analysis, guard);

    @Test
    void recoversIfReportSavedButGatewayCompletionCommitFailed() {
        configureUpload();
        var report = report();
        var databaseFailure = new IllegalStateException("database unavailable");
        when(analysis.analyze(any())).thenReturn(report);
        when(registry.complete(ID, REPORT_ID)).thenThrow(databaseFailure);
        when(registry.fail(ID)).thenReturn(submission(SubmissionStatus.ERROR));

        var failure = assertThrows(SubmissionProcessingException.class, this::submit);

        assertThat(failure.getCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(failure.getSubmissionId()).isEqualTo(ID);
        assertThat(failure.getCause()).isSameAs(databaseFailure);
        assertThat(guard.isActive(ID)).isFalse();
        when(registry.get(ID)).thenReturn(submission(SubmissionStatus.ERROR));
        when(analysis.findBySubmission(ID)).thenReturn(Optional.of(report));
        when(registry.reconcileReport(ID, REPORT_ID)).thenReturn(submission(SubmissionStatus.COMPLETED));

        var recovered = service.retry(ID);

        assertThat(recovered.submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(recovered.report()).isEqualTo(report);
        verify(store, times(1)).upload(any());
        verify(analysis, times(1)).analyze(any());
    }

    @Test
    void preservesOriginalFailureIfBothLookupAndErrorCommitFail() {
        configureUpload();
        var original = new RemoteServiceException(RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_TIMEOUT, true, null);
        var lookupFailure = new RemoteServiceException(
                RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_UNAVAILABLE, false, null);
        var persistenceFailure = new IllegalStateException("database unavailable");
        when(analysis.analyze(any())).thenThrow(original);
        when(analysis.findBySubmission(ID)).thenThrow(lookupFailure);
        when(registry.fail(ID)).thenThrow(persistenceFailure);

        var failure = assertThrows(SubmissionProcessingException.class, this::submit);

        assertThat(failure.getCause()).isSameAs(original);
        assertThat(failure.getSubmissionId()).isEqualTo(ID);
        assertThat(failure.getCode()).isEqualTo(ErrorCode.DEPENDENCY_TIMEOUT);
        assertThat(original.getSuppressed()).containsExactly(lookupFailure, persistenceFailure);
        assertThat(guard.isActive(ID)).isFalse();
    }

    @Test
    void doesNotHideTimeoutIfImmediateReconciliationCommitFails() {
        configureUpload();
        var original = new RemoteServiceException(RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_TIMEOUT, true, null);
        var databaseFailure = new IllegalStateException("database unavailable");
        when(analysis.analyze(any())).thenThrow(original);
        when(analysis.findBySubmission(ID)).thenReturn(Optional.of(report()));
        when(registry.reconcileReport(ID, REPORT_ID)).thenThrow(databaseFailure);

        var failure = assertThrows(SubmissionProcessingException.class, this::submit);

        assertThat(failure.getCause()).isSameAs(original);
        assertThat(original.getSuppressed()).containsExactly(databaseFailure);
        assertThat(guard.isActive(ID)).isFalse();
        verify(registry).fail(ID);
        verify(analysis, times(1)).analyze(any());
    }

    private void configureUpload() {
        when(registry.register(METADATA)).thenReturn(submission(SubmissionStatus.RECEIVED));
        when(store.upload(any())).thenReturn(new ArtifactResponse(ARTIFACT_ID, "work.zip", "application/zip", 1, TIME));
        when(registry.markStored(ID, ARTIFACT_ID)).thenReturn(submission(SubmissionStatus.STORED));
        when(registry.startAnalysis(ID)).thenReturn(submission(SubmissionStatus.ANALYZING));
    }

    private void submit() {
        service.submit(METADATA,
                new ArtifactUpload("work.zip", "application/zip", new ByteArrayInputStream(new byte[]{1})), 1);
    }

    private static SubmissionResponse submission(SubmissionStatus status) {
        return new SubmissionResponse(ID, METADATA, TIME, status,
                status == SubmissionStatus.RECEIVED ? null : ARTIFACT_ID,
                status == SubmissionStatus.COMPLETED ? REPORT_ID : null);
    }

    private static BuildReportResponse report() {
        return new BuildReportResponse(REPORT_ID, ID, ARTIFACT_ID, METADATA, TIME, BuildStatus.PASSED,
                List.of(new CheckResult("ZIP_VALID", CheckStatus.PASSED, "ZIP")));
    }
}
