package ru.hse.vyshbuild.contracts.report;

import java.util.List;
import ru.hse.vyshbuild.contracts.submission.SubmissionResult;

public record AssignmentReportsResponse(
        String assignmentId,
        // Включает сдачи без отчёта: в ожидании анализа или с технической ошибкой.
        List<SubmissionResult> submissions
) {
    public AssignmentReportsResponse {
        submissions = List.copyOf(submissions);
    }
}
