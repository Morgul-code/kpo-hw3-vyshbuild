package ru.hse.vyshbuild.contracts.submission;

import ru.hse.vyshbuild.contracts.report.BuildReportResponse;

public record SubmissionResult(
        SubmissionResponse submission,
        // null, если анализ ещё не завершён или завершился технической ошибкой.
        BuildReportResponse report
) {
}
