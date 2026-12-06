package ru.hse.vyshbuild.analysis.service;

import java.util.Objects;
import java.util.concurrent.Semaphore;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import ru.hse.vyshbuild.analysis.client.ArtifactSource;
import ru.hse.vyshbuild.analysis.config.AnalysisExecutionProperties;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;

@Service
public class AnalysisService {
    private final ArtifactSource artifacts;
    private final JavaBuildAnalyzer analyzer;
    private final BuildReportRegistry reports;
    private final Semaphore slots;

    public AnalysisService(
            ArtifactSource artifacts, JavaBuildAnalyzer analyzer, BuildReportRegistry reports,
            AnalysisExecutionProperties properties
    ) {
        this.artifacts = artifacts;
        this.analyzer = analyzer;
        this.reports = reports;
        slots = new Semaphore(properties.maxConcurrent());
    }

    // Без @Transactional: сетевой вызов и анализ не удерживают транзакцию БД.
    public AnalysisOutcome analyze(AnalysisRequest request) {
        Objects.requireNonNull(request, "request");
        var existing = reports.findBySubmission(request.submissionId());
        if (existing.isPresent()) {
            return reuse(existing.orElseThrow(), request);
        }
        if (!slots.tryAcquire()) {
            throw new AnalysisBusyException();
        }
        try {
            existing = reports.findBySubmission(request.submissionId());
            if (existing.isPresent()) {
                return reuse(existing.orElseThrow(), request);
            }
            var checks = artifacts.withContent(request.artifactId(), analyzer::analyze);
            try {
                return new AnalysisOutcome(reports.create(request, checks), true);
            } catch (DataIntegrityViolationException exception) {
                // create() уже вышел через транзакционный proxy и откатился: можно безопасно читать победителя.
                var concurrent = reports.findBySubmission(request.submissionId());
                if (concurrent.isPresent()) {
                    return reuse(concurrent.orElseThrow(), request);
                }
                throw exception;
            }
        } finally {
            slots.release();
        }
    }

    private static AnalysisOutcome reuse(BuildReportResponse report, AnalysisRequest request) {
        if (!report.artifactId().equals(request.artifactId()) || !report.metadata().equals(request.metadata())) {
            throw new AnalysisConflictException();
        }
        return new AnalysisOutcome(report, false);
    }
}
