package ru.hse.vyshbuild.analysis.service;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshbuild.analysis.domain.BuildReportEntity;
import ru.hse.vyshbuild.analysis.domain.ReportCheck;
import ru.hse.vyshbuild.analysis.repository.BuildReportRepository;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;

@Service
@Transactional(readOnly = true)
public class BuildReportRegistry {
    private final BuildReportRepository repository;
    private final Clock clock;

    public BuildReportRegistry(BuildReportRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional
    public BuildReportResponse create(AnalysisRequest request, List<CheckResult> checks) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(request.metadata(), "metadata");
        Objects.requireNonNull(checks, "checks");
        var values = checks.stream()
                .map(check -> new ReportCheck(check.code(), check.status(), check.message()))
                .toList();
        var report = new BuildReportEntity(
                request.submissionId(), request.artifactId(),
                request.metadata().studentId(), request.metadata().assignmentId(), clock.instant(), values
        );
        return toResponse(repository.saveAndFlush(report));
    }

    public BuildReportResponse get(UUID reportId) {
        return repository.findById(reportId)
                .map(BuildReportRegistry::toResponse)
                .orElseThrow(() -> new BuildReportNotFoundException("reportId", reportId));
    }

    public Optional<BuildReportResponse> findBySubmission(UUID submissionId) {
        return repository.findBySubmissionId(Objects.requireNonNull(submissionId, "submissionId"))
                .map(BuildReportRegistry::toResponse);
    }

    public BuildReportResponse getBySubmission(UUID submissionId) {
        return findBySubmission(submissionId)
                .orElseThrow(() -> new BuildReportNotFoundException("submissionId", submissionId));
    }

    public List<BuildReportResponse> listByAssignment(String assignmentId) {
        if (assignmentId == null || assignmentId.isBlank() || assignmentId.length() > 128) {
            throw new IllegalArgumentException("Invalid assignmentId");
        }
        return repository.findAllByAssignmentIdOrderByCompletedAtAscIdAsc(assignmentId).stream()
                .map(BuildReportRegistry::toResponse)
                .toList();
    }

    private static BuildReportResponse toResponse(BuildReportEntity report) {
        var checks = report.getChecks().stream()
                .map(check -> new CheckResult(check.getCode(), check.getStatus(), check.getMessage()))
                .toList();
        return new BuildReportResponse(
                report.getId(),
                report.getSubmissionId(),
                report.getArtifactId(),
                new SubmissionMetadata(report.getStudentId(), report.getAssignmentId()),
                report.getCompletedAt(),
                report.getStatus(),
                checks
        );
    }
}
