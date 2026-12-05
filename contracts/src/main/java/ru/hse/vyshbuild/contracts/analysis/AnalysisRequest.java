package ru.hse.vyshbuild.contracts.analysis;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;

public record AnalysisRequest(
        @NotNull UUID submissionId,
        @NotNull UUID artifactId,
        @NotNull @Valid SubmissionMetadata metadata
) {
}
