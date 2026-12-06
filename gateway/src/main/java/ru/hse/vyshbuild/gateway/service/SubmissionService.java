package ru.hse.vyshbuild.gateway.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResult;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.ArtifactUpload;
import ru.hse.vyshbuild.gateway.client.StoreClient;

@Service
public class SubmissionService {
    private final SubmissionRegistry registry;
    private final SubmissionValidator validator;
    private final StoreClient store;
    private final AnalysisClient analysis;

    public SubmissionService(
            SubmissionRegistry registry, SubmissionValidator validator, StoreClient store, AnalysisClient analysis
    ) {
        this.registry = registry;
        this.validator = validator;
        this.store = store;
        this.analysis = analysis;
    }

    // HTTP-вызовы не должны удерживать транзакцию БД. Каждый вызов реестра коммитится отдельно.
    @Transactional(propagation = Propagation.NEVER)
    public SubmissionResult submit(SubmissionMetadata metadata, ArtifactUpload upload, long size) {
        validator.validate(metadata, upload, size);
        var received = registry.register(metadata);
        var id = received.submissionId();
        try {
            var artifact = store.upload(upload);
            registry.markStored(id, artifact.artifactId());
            registry.startAnalysis(id);
            var report = analysis.analyze(new AnalysisRequest(id, artifact.artifactId(), metadata));
            var completed = registry.complete(id, report.reportId());
            return new SubmissionResult(completed, report);
        } catch (RuntimeException exception) {
            try {
                registry.fail(id);
            } catch (RuntimeException persistenceFailure) {
                // Не теряем исходную причину и идентификатор уже зарегистрированной сдачи.
                exception.addSuppressed(persistenceFailure);
            }
            throw new SubmissionProcessingException(id, exception);
        }
    }
}
