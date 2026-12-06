package ru.hse.vyshbuild.gateway.controller;

import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import ru.hse.vyshbuild.contracts.ApiPaths;
import ru.hse.vyshbuild.contracts.report.AssignmentReportsResponse;
import ru.hse.vyshbuild.contracts.report.AssignmentSummaryResponse;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.gateway.service.ReportQueryService;

@RestController
public class ReportController {
    private final ReportQueryService service;

    public ReportController(ReportQueryService service) {
        this.service = service;
    }

    @GetMapping(path = ApiPaths.SUBMISSION_REPORT, produces = MediaType.APPLICATION_JSON_VALUE)
    public BuildReportResponse report(@PathVariable UUID submissionId) {
        return service.report(submissionId);
    }

    @GetMapping(path = ApiPaths.ASSIGNMENT_REPORTS, produces = MediaType.APPLICATION_JSON_VALUE)
    public AssignmentReportsResponse reports(@PathVariable String assignmentId) {
        return service.reports(assignmentId);
    }

    @GetMapping(path = ApiPaths.ASSIGNMENT_SUMMARY, produces = MediaType.APPLICATION_JSON_VALUE)
    public AssignmentSummaryResponse summary(@PathVariable String assignmentId) {
        return service.summary(assignmentId);
    }
}
