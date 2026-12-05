package ru.hse.vyshbuild.contracts.report;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;

public record BuildReportResponse(
        UUID reportId,
        UUID submissionId,
        UUID artifactId,
        SubmissionMetadata metadata,
        Instant completedAt,
        BuildStatus status,
        List<CheckResult> checks
) {
    public BuildReportResponse {
        Objects.requireNonNull(status, "status");
        checks = List.copyOf(checks);
    }

    @JsonProperty(value = "successful", access = JsonProperty.Access.READ_ONLY)
    public boolean successful() {
        return status == BuildStatus.PASSED;
    }
}
