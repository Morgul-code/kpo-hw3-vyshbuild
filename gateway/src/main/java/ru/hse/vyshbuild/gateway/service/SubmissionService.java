package ru.hse.vyshbuild.gateway.service;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionResult;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.ArtifactUpload;
import ru.hse.vyshbuild.gateway.client.RemoteService;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;
import ru.hse.vyshbuild.gateway.client.StoreClient;

@Service
public class SubmissionService {
    private final SubmissionRegistry registry;
    private final SubmissionValidator validator;
    private final StoreClient store;
    private final AnalysisClient analysis;
    private final SubmissionOperationGuard operations;

    public SubmissionService(
            SubmissionRegistry registry, SubmissionValidator validator, StoreClient store, AnalysisClient analysis,
            SubmissionOperationGuard operations
    ) {
        this.registry = registry;
        this.validator = validator;
        this.store = store;
        this.analysis = analysis;
        this.operations = operations;
    }

    // HTTP-вызовы не должны удерживать транзакцию БД. Каждый вызов реестра коммитится отдельно.
    @Transactional(propagation = Propagation.NEVER)
    public SubmissionResult submit(SubmissionMetadata metadata, ArtifactUpload upload, long size) {
        validator.validate(metadata, upload, size);
        var received = registry.register(metadata);
        var id = received.submissionId();
        try (var operation = operations.acquire(id)) {
            try {
                var artifact = store.upload(upload);
                registry.markStored(id, artifact.artifactId());
                return analyze(registry.startAnalysis(id));
            } catch (RuntimeException exception) {
                throw recordFailure(id, exception);
            }
        }
    }

    @Transactional(propagation = Propagation.NEVER)
    public SubmissionResult retry(UUID submissionId) {
        var submission = registry.get(submissionId);
        // До захвата guard: retry сдачи без артефакта не должен мешать исходной загрузке.
        if (submission.artifactId() == null) {
            throw new SubmissionConflictException(submissionId, operations.isActive(submissionId)
                    ? SubmissionConflictException.Reason.IN_PROGRESS : SubmissionConflictException.Reason.ARTIFACT_UNKNOWN);
        }
        try (var operation = operations.acquire(submissionId)) {
            submission = registry.get(submissionId);
            if (submission.status() == SubmissionStatus.COMPLETED) {
                try {
                    var report = matching(analysis.report(submission.reportId()), submission);
                    if (!submission.reportId().equals(report.reportId())) {
                        throw badReport();
                    }
                    return new SubmissionResult(submission, report);
                } catch (RuntimeException exception) {
                    // Сбой чтения отчёта не отменяет уже завершённую сдачу.
                    throw new SubmissionProcessingException(submissionId, exception);
                }
            }
            try {
                var existing = analysis.findBySubmission(submissionId);
                if (existing.isPresent()) {
                    return reconcile(submission, existing.orElseThrow());
                }
                // Только настоящий NOT_FOUND разрешает POST; ошибка GET не равна отсутствию отчёта.
                return analyze(registry.resumeAnalysis(submissionId));
            } catch (RuntimeException exception) {
                throw recordFailure(submissionId, exception);
            }
        }
    }

    private SubmissionResult analyze(SubmissionResponse submission) {
        final BuildReportResponse report;
        try {
            report = analysis.analyze(new AnalysisRequest(
                    submission.submissionId(), submission.artifactId(), submission.metadata()));
        } catch (RemoteServiceException exception) {
            if (exception.getService() == RemoteService.ANALYSIS && exception.isOutcomeUnknown()) {
                try {
                    var existing = analysis.findBySubmission(submission.submissionId());
                    if (existing.isPresent()) {
                        return reconcile(submission, existing.orElseThrow());
                    }
                } catch (RuntimeException recoveryFailure) {
                    exception.addSuppressed(recoveryFailure);
                }
            }
            // Не повторяем POST автоматически, даже если проверочный GET пока вернул NOT_FOUND.
            throw exception;
        }
        matching(report, submission);
        return new SubmissionResult(registry.complete(submission.submissionId(), report.reportId()), report);
    }

    private SubmissionResult reconcile(SubmissionResponse submission, BuildReportResponse report) {
        matching(report, submission);
        return new SubmissionResult(registry.reconcileReport(submission.submissionId(), report.reportId()), report);
    }

    private BuildReportResponse matching(BuildReportResponse report, SubmissionResponse submission) {
        if (report == null || report.reportId() == null || !submission.submissionId().equals(report.submissionId())
                || !submission.artifactId().equals(report.artifactId()) || !submission.metadata().equals(report.metadata())) {
            throw badReport();
        }
        return report;
    }

    private RemoteServiceException badReport() {
        return new RemoteServiceException(RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false, null);
    }

    private SubmissionProcessingException recordFailure(UUID id, RuntimeException exception) {
        try {
            registry.fail(id);
        } catch (RuntimeException persistenceFailure) {
            // Не теряем исходную причину и идентификатор уже зарегистрированной сдачи.
            exception.addSuppressed(persistenceFailure);
        }
        return new SubmissionProcessingException(id, exception);
    }
}
