package ru.hse.vyshbuild.gateway.client;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;

public interface AnalysisClient extends AutoCloseable {
    BuildReportResponse analyze(AnalysisRequest request);

    BuildReportResponse report(UUID reportId);

    Optional<BuildReportResponse> findBySubmission(UUID submissionId);

    List<BuildReportResponse> reportsByAssignment(String assignmentId);

    @Override
    void close();
}
