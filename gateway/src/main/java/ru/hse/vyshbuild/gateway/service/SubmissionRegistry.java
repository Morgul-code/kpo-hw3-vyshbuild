package ru.hse.vyshbuild.gateway.service;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.gateway.domain.SubmissionEntity;
import ru.hse.vyshbuild.gateway.repository.SubmissionRepository;

@Service
@Transactional
public class SubmissionRegistry {
    private final SubmissionRepository repository;
    private final Clock clock;

    public SubmissionRegistry(SubmissionRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public SubmissionResponse register(SubmissionMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        var submission = repository.save(new SubmissionEntity(
                metadata.studentId(), metadata.assignmentId(), clock.instant()
        ));
        return toResponse(submission);
    }

    @Transactional(readOnly = true)
    public SubmissionResponse get(UUID submissionId) {
        return toResponse(find(submissionId));
    }

    @Transactional(readOnly = true)
    public List<SubmissionResponse> listByAssignment(String assignmentId) {
        if (assignmentId == null || assignmentId.isBlank() || assignmentId.length() > 128) {
            throw new IllegalArgumentException("Invalid assignmentId");
        }
        return repository.findAllByAssignmentIdOrderBySubmittedAtAscIdAsc(assignmentId).stream()
                .map(SubmissionRegistry::toResponse)
                .toList();
    }

    public SubmissionResponse markStored(UUID submissionId, UUID artifactId) {
        var submission = find(submissionId);
        submission.markStored(artifactId);
        return toResponse(submission);
    }

    public SubmissionResponse startAnalysis(UUID submissionId) {
        var submission = find(submissionId);
        submission.startAnalysis();
        return toResponse(submission);
    }

    public SubmissionResponse complete(UUID submissionId, UUID reportId) {
        var submission = find(submissionId);
        submission.complete(reportId);
        return toResponse(submission);
    }

    public SubmissionResponse fail(UUID submissionId) {
        var submission = find(submissionId);
        submission.fail();
        return toResponse(submission);
    }

    public SubmissionResponse resumeAnalysis(UUID submissionId) {
        var submission = find(submissionId);
        submission.resumeAnalysis();
        return toResponse(submission);
    }

    public SubmissionResponse reconcileReport(UUID submissionId, UUID reportId) {
        var submission = find(submissionId);
        submission.reconcileReport(reportId);
        return toResponse(submission);
    }

    private SubmissionEntity find(UUID submissionId) {
        return repository.findById(submissionId).orElseThrow(() -> new SubmissionNotFoundException(submissionId));
    }

    private static SubmissionResponse toResponse(SubmissionEntity submission) {
        return new SubmissionResponse(
                submission.getId(),
                new SubmissionMetadata(submission.getStudentId(), submission.getAssignmentId()),
                submission.getSubmittedAt(),
                submission.getStatus(),
                submission.getArtifactId(),
                submission.getReportId()
        );
    }
}
