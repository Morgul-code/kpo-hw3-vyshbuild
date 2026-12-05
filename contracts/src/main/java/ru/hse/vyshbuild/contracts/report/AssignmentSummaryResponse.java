package ru.hse.vyshbuild.contracts.report;

public record AssignmentSummaryResponse(
        String assignmentId,
        long totalSubmissions,
        long pendingSubmissions,
        long completedSubmissions,
        long erroredSubmissions,
        long successfulBuilds,
        long failedBuilds
) {
}
