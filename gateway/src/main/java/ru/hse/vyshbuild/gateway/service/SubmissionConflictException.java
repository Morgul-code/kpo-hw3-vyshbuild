package ru.hse.vyshbuild.gateway.service;

import java.util.UUID;

public class SubmissionConflictException extends RuntimeException {
    public enum Reason {
        IN_PROGRESS,
        ARTIFACT_UNKNOWN,
        REPORT_NOT_READY
    }

    private final UUID submissionId;
    private final Reason reason;

    public SubmissionConflictException(UUID submissionId, Reason reason) {
        super("Cannot retry submission " + submissionId + ": " + reason);
        this.submissionId = submissionId;
        this.reason = reason;
    }

    public UUID getSubmissionId() {
        return submissionId;
    }

    public Reason getReason() {
        return reason;
    }
}
