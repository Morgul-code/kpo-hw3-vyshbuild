package ru.hse.vyshbuild.gateway.service;

import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.gateway.client.RemoteService;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;

final class SubmissionReportContracts {
    private SubmissionReportContracts() {
    }

    static BuildReportResponse matching(BuildReportResponse report, SubmissionResponse submission) {
        if (report == null || report.reportId() == null || submission.artifactId() == null
                || !submission.submissionId().equals(report.submissionId())
                || !submission.artifactId().equals(report.artifactId()) || !submission.metadata().equals(report.metadata())
                || (submission.reportId() != null && !submission.reportId().equals(report.reportId()))) {
            throw badResponse();
        }
        return report;
    }

    static RemoteServiceException badResponse() {
        return new RemoteServiceException(RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false, null);
    }
}
