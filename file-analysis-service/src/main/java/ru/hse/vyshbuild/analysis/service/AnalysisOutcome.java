package ru.hse.vyshbuild.analysis.service;

import ru.hse.vyshbuild.contracts.report.BuildReportResponse;

public record AnalysisOutcome(BuildReportResponse report, boolean created) {
}
