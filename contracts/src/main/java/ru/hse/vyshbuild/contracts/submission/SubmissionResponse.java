package ru.hse.vyshbuild.contracts.submission;

import java.time.Instant;
import java.util.UUID;

public record SubmissionResponse(
        UUID submissionId,
        SubmissionMetadata metadata,
        Instant submittedAt,
        SubmissionStatus status,
        // Пока файл не сохранён, artifactId отсутствует.
        UUID artifactId,
        // Пока отчёт не получен, reportId отсутствует.
        UUID reportId
) {
}
