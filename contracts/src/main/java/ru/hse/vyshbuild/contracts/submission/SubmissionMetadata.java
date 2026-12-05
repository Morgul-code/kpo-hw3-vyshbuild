package ru.hse.vyshbuild.contracts.submission;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SubmissionMetadata(
        @NotBlank @Size(max = 128) String studentId,
        @NotBlank @Size(max = 128) String assignmentId
) {
}
