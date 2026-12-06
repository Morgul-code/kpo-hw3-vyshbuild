package ru.hse.vyshbuild.analysis.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hse.vyshbuild.analysis.service.AnalysisService;
import ru.hse.vyshbuild.analysis.service.BuildReportRegistry;
import ru.hse.vyshbuild.contracts.ApiPaths;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;

@RestController
public class AnalysisController {
    private final AnalysisService service;
    private final BuildReportRegistry reports;

    public AnalysisController(AnalysisService service, BuildReportRegistry reports) {
        this.service = service;
        this.reports = reports;
    }

    @PostMapping(path = ApiPaths.ANALYSES, consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<BuildReportResponse> analyze(@Valid @RequestBody AnalysisRequest request) {
        var outcome = service.analyze(request);
        var location = URI.create(ApiPaths.BUILD_REPORT.replace("{reportId}", outcome.report().reportId().toString()));
        return outcome.created()
                ? ResponseEntity.created(location).body(outcome.report())
                : ResponseEntity.ok().location(location).body(outcome.report());
    }

    @GetMapping(path = ApiPaths.BUILD_REPORT, produces = MediaType.APPLICATION_JSON_VALUE)
    public BuildReportResponse report(@PathVariable UUID reportId) {
        return reports.get(reportId);
    }

    @GetMapping(path = ApiPaths.BUILD_REPORT_BY_SUBMISSION, produces = MediaType.APPLICATION_JSON_VALUE)
    public BuildReportResponse reportBySubmission(@PathVariable UUID submissionId) {
        return reports.getBySubmission(submissionId);
    }

    @GetMapping(path = ApiPaths.BUILD_REPORTS_BY_ASSIGNMENT, produces = MediaType.APPLICATION_JSON_VALUE)
    public List<BuildReportResponse> reportsByAssignment(@PathVariable @NotBlank @Size(max = 128) String assignmentId) {
        return reports.listByAssignment(assignmentId);
    }
}
