package ru.hse.vyshbuild.analysis.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

@Entity
@Table(name = "build_reports")
public class BuildReportEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "submission_id", nullable = false, updatable = false, unique = true)
    private UUID submissionId;

    @Column(name = "artifact_id", nullable = false, updatable = false)
    private UUID artifactId;

    @Column(name = "student_id", nullable = false, updatable = false, length = 128)
    private String studentId;

    @Column(name = "assignment_id", nullable = false, updatable = false, length = 128)
    private String assignmentId;

    @Column(name = "completed_at", nullable = false, updatable = false)
    private Instant completedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private BuildStatus status;

    @ElementCollection
    @CollectionTable(name = "report_checks", joinColumns = @JoinColumn(name = "report_id", nullable = false))
    @OrderColumn(name = "check_order", nullable = false)
    private List<ReportCheck> checks;

    protected BuildReportEntity() {
    }

    public BuildReportEntity(
            UUID submissionId, UUID artifactId, String studentId, String assignmentId,
            Instant completedAt, List<ReportCheck> checks
    ) {
        this.submissionId = Objects.requireNonNull(submissionId, "submissionId");
        this.artifactId = Objects.requireNonNull(artifactId, "artifactId");
        this.studentId = requireIdentifier(studentId, "studentId");
        this.assignmentId = requireIdentifier(assignmentId, "assignmentId");
        this.completedAt = Objects.requireNonNull(completedAt, "completedAt");
        Objects.requireNonNull(checks, "checks");
        if (checks.isEmpty()) {
            throw new IllegalArgumentException("Report must contain at least one check");
        }
        this.checks = new ArrayList<>(checks);
        var codes = new HashSet<String>();
        for (var check : this.checks) {
            Objects.requireNonNull(check, "check");
            if (!codes.add(check.getCode())) {
                throw new IllegalArgumentException("Check codes must be unique within a report");
            }
        }
        boolean failed = this.checks.stream().anyMatch(check -> check.getStatus() == CheckStatus.FAILED);
        boolean passed = this.checks.stream().anyMatch(check -> check.getStatus() == CheckStatus.PASSED);
        status = passed && !failed ? BuildStatus.PASSED : BuildStatus.FAILED;
    }

    public UUID getId() {
        return id;
    }

    public UUID getSubmissionId() {
        return submissionId;
    }

    public UUID getArtifactId() {
        return artifactId;
    }

    public String getStudentId() {
        return studentId;
    }

    public String getAssignmentId() {
        return assignmentId;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public BuildStatus getStatus() {
        return status;
    }

    public List<ReportCheck> getChecks() {
        return List.copyOf(checks);
    }

    private static String requireIdentifier(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 128) {
            throw new IllegalArgumentException(field + " must contain between 1 and 128 characters");
        }
        return value;
    }
}
