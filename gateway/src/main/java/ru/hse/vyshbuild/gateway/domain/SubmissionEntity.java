package ru.hse.vyshbuild.gateway.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;

@Entity
@Table(name = "submissions")
public class SubmissionEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "student_id", nullable = false, updatable = false, length = 128)
    private String studentId;

    @Column(name = "assignment_id", nullable = false, updatable = false, length = 128)
    private String assignmentId;

    @Column(name = "submitted_at", nullable = false, updatable = false)
    private Instant submittedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private SubmissionStatus status;

    // Только идентификаторы: артефакт и отчёт принадлежат другим сервисам.
    @Column(name = "artifact_id")
    private UUID artifactId;

    @Column(name = "report_id")
    private UUID reportId;

    @Version
    @Column(nullable = false)
    private long version;

    protected SubmissionEntity() {
    }

    public SubmissionEntity(String studentId, String assignmentId, Instant submittedAt) {
        this.studentId = requireIdentifier(studentId, "studentId");
        this.assignmentId = requireIdentifier(assignmentId, "assignmentId");
        this.submittedAt = Objects.requireNonNull(submittedAt, "submittedAt");
        status = SubmissionStatus.RECEIVED;
    }

    public void markStored(UUID artifactId) {
        requireStatus(SubmissionStatus.RECEIVED);
        this.artifactId = Objects.requireNonNull(artifactId, "artifactId");
        status = SubmissionStatus.STORED;
    }

    public void startAnalysis() {
        requireStatus(SubmissionStatus.STORED);
        status = SubmissionStatus.ANALYZING;
    }

    public void complete(UUID reportId) {
        requireStatus(SubmissionStatus.ANALYZING);
        this.reportId = Objects.requireNonNull(reportId, "reportId");
        status = SubmissionStatus.COMPLETED;
    }

    public void fail() {
        if (status == SubmissionStatus.COMPLETED) {
            throw new SubmissionStateException("Completed submission cannot become a technical error");
        }
        // Повторная фиксация той же технической ошибки не меняет результат.
        status = SubmissionStatus.ERROR;
    }

    public void resumeAnalysis() {
        requireRecoverable();
        status = SubmissionStatus.ANALYZING;
    }

    public void reconcileReport(UUID reportId) {
        Objects.requireNonNull(reportId, "reportId");
        if (status == SubmissionStatus.COMPLETED) {
            if (!reportId.equals(this.reportId)) {
                throw new SubmissionStateException("Completed report cannot be replaced");
            }
            return;
        }
        requireRecoverable();
        this.reportId = reportId;
        status = SubmissionStatus.COMPLETED;
    }

    private void requireRecoverable() {
        if (artifactId == null || status == SubmissionStatus.RECEIVED || status == SubmissionStatus.COMPLETED) {
            throw new SubmissionStateException("Only an unfinished submission with a known artifact can be recovered");
        }
    }

    public UUID getId() {
        return id;
    }

    public String getStudentId() {
        return studentId;
    }

    public String getAssignmentId() {
        return assignmentId;
    }

    public Instant getSubmittedAt() {
        return submittedAt;
    }

    public SubmissionStatus getStatus() {
        return status;
    }

    public UUID getArtifactId() {
        return artifactId;
    }

    public UUID getReportId() {
        return reportId;
    }

    public long getVersion() {
        return version;
    }

    private void requireStatus(SubmissionStatus expected) {
        if (status != expected) {
            throw new SubmissionStateException("Expected submission status " + expected + ", but was " + status);
        }
    }

    private static String requireIdentifier(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 128) {
            throw new IllegalArgumentException(field + " must contain between 1 and 128 characters");
        }
        return value;
    }
}
