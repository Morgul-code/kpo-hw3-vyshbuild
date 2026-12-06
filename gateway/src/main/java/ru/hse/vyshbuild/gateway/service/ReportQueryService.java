package ru.hse.vyshbuild.gateway.service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshbuild.contracts.report.AssignmentReportsResponse;
import ru.hse.vyshbuild.contracts.report.AssignmentSummaryResponse;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionResult;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;

import static ru.hse.vyshbuild.gateway.service.SubmissionReportContracts.badResponse;
import static ru.hse.vyshbuild.gateway.service.SubmissionReportContracts.matching;

@Service
@Transactional(propagation = Propagation.NEVER)
public class ReportQueryService {
    private final SubmissionRegistry registry;
    private final SubmissionValidator validator;
    private final AnalysisClient analysis;

    public ReportQueryService(SubmissionRegistry registry, SubmissionValidator validator, AnalysisClient analysis) {
        this.registry = registry;
        this.validator = validator;
        this.analysis = analysis;
    }

    public BuildReportResponse report(UUID submissionId) {
        var submission = registry.get(submissionId);
        if (submission.status() != SubmissionStatus.COMPLETED) {
            throw new SubmissionConflictException(submissionId, SubmissionConflictException.Reason.REPORT_NOT_READY);
        }
        try {
            return matching(analysis.report(submission.reportId()), submission);
        } catch (RuntimeException exception) {
            throw new ReportQueryException(submissionId, exception);
        }
    }

    public AssignmentReportsResponse reports(String assignmentId) {
        validator.validateAssignment(assignmentId);
        // Снимок реестра читается короткой транзакцией до HTTP. Порядок задаётся submittedAt, submissionId.
        var submissions = registry.listByAssignment(assignmentId);
        if (submissions.stream().noneMatch(submission -> submission.status() == SubmissionStatus.COMPLETED)) {
            return new AssignmentReportsResponse(assignmentId,
                    submissions.stream().map(submission -> new SubmissionResult(submission, null)).toList());
        }
        try {
            var bySubmission = new HashMap<UUID, BuildReportResponse>();
            var reportIds = new HashSet<UUID>();
            // Один пакетный GET вместо отдельного вызова для каждой сдачи.
            for (var report : analysis.reportsByAssignment(assignmentId)) {
                if (report == null || report.reportId() == null || report.submissionId() == null
                        || report.metadata() == null || !assignmentId.equals(report.metadata().assignmentId())
                        || !reportIds.add(report.reportId()) || bySubmission.putIfAbsent(report.submissionId(), report) != null) {
                    throw badResponse();
                }
            }
            var results = submissions.stream().map(submission -> {
                if (submission.status() != SubmissionStatus.COMPLETED) {
                    // Даже сохранённый Analyze отчёт не завершает сдачу через GET: для этого существует retry.
                    return new SubmissionResult(submission, null);
                }
                return new SubmissionResult(submission, matching(bySubmission.get(submission.submissionId()), submission));
            }).toList();
            // Чужие/более новые сдачи из Analyze не добавляются в снимок реестра Gateway.
            return new AssignmentReportsResponse(assignmentId, results);
        } catch (RuntimeException exception) {
            throw new ReportQueryException(null, exception);
        }
    }

    public AssignmentSummaryResponse summary(String assignmentId) {
        var reports = reports(assignmentId);
        long pending = 0;
        long completed = 0;
        long errored = 0;
        long successful = 0;
        long failed = 0;
        // Считаем все попытки, а не только последнюю/лучшую сдачу каждого студента.
        for (var result : reports.submissions()) {
            switch (result.submission().status()) {
                case RECEIVED, STORED, ANALYZING -> pending++;
                case ERROR -> errored++;
                case COMPLETED -> {
                    completed++;
                    if (result.report().successful()) {
                        successful++;
                    } else {
                        failed++;
                    }
                }
            }
        }
        return new AssignmentSummaryResponse(assignmentId, reports.submissions().size(),
                pending, completed, errored, successful, failed);
    }
}
