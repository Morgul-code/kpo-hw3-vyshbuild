package ru.hse.vyshbuild.gateway.service;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.ArtifactUpload;
import ru.hse.vyshbuild.gateway.client.ArtifactUploadException;
import ru.hse.vyshbuild.gateway.client.RemoteService;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;
import ru.hse.vyshbuild.gateway.client.StoreClient;
import ru.hse.vyshbuild.gateway.repository.SubmissionRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:submission-service-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                "clients.max-upload-size=4KB"
        }
)
@ActiveProfiles("test")
class SubmissionServiceTest {
    private static final SubmissionMetadata METADATA = new SubmissionMetadata("студент-1", "ДЗ-3");
    private static final UUID ARTIFACT_ID = UUID.randomUUID();

    @Autowired
    private SubmissionService service;
    @Autowired
    private SubmissionRepository repository;
    @Autowired
    private SubmissionRegistry registry;
    @Autowired
    private PlatformTransactionManager transactions;
    @MockitoBean
    private StoreClient store;
    @MockitoBean
    private AnalysisClient analysis;

    @AfterEach
    void cleanUp() {
        repository.deleteAll();
    }

    @ParameterizedTest
    @EnumSource(BuildStatus.class)
    @DisplayName("Каждый шаг коммитится до HTTP; зелёный и красный отчёты завершают сдачу")
    void commitsEveryStepWithoutHoldingTransaction(BuildStatus status) {
        var upload = upload("работа.ZIP");
        when(store.upload(upload)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var received = repository.findAll().getFirst();
            assertThat(received.getStatus()).isEqualTo(SubmissionStatus.RECEIVED);
            assertThat(received.getVersion()).isZero();
            return artifact();
        });
        when(analysis.analyze(any())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            AnalysisRequest request = invocation.getArgument(0);
            var analyzing = repository.findById(request.submissionId()).orElseThrow();
            assertThat(analyzing.getStatus()).isEqualTo(SubmissionStatus.ANALYZING);
            assertThat(analyzing.getArtifactId()).isEqualTo(ARTIFACT_ID);
            assertThat(analyzing.getVersion()).isEqualTo(2);
            assertThat(request.metadata()).isEqualTo(METADATA);
            return report(request, status);
        });

        var result = service.submit(METADATA, upload, 1);

        assertThat(result.submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(result.submission().reportId()).isEqualTo(result.report().reportId());
        assertThat(result.report().status()).isEqualTo(status);
        assertThat(result.report().successful()).isEqualTo(status == BuildStatus.PASSED);
        var persisted = registry.get(result.submission().submissionId());
        assertThat(persisted.metadata()).isEqualTo(result.submission().metadata());
        assertThat(persisted.status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(persisted.artifactId()).isEqualTo(ARTIFACT_ID);
        assertThat(persisted.reportId()).isEqualTo(result.report().reportId());
        assertThat(repository.findById(persisted.submissionId()).orElseThrow().getVersion()).isEqualTo(3);
        verify(store, times(1)).upload(upload);
        verify(analysis, times(1)).analyze(any());
    }

    @Test
    @DisplayName("Сбой Store оставляет ERROR с submissionId и не запускает Analyze")
    void recordsStoreFailure() {
        var remote = new RemoteServiceException(RemoteService.STORE, ErrorCode.DEPENDENCY_TIMEOUT, true, null);
        when(store.upload(any())).thenThrow(remote);

        var failure = assertThrows(SubmissionProcessingException.class,
                () -> service.submit(METADATA, upload("work.zip"), 1));

        assertThat(failure.getCode()).isEqualTo(ErrorCode.DEPENDENCY_TIMEOUT);
        assertThat(failure.getCause()).isSameAs(remote);
        assertThat(remote.isOutcomeUnknown()).isTrue();
        var persisted = registry.get(failure.getSubmissionId());
        assertThat(persisted.status()).isEqualTo(SubmissionStatus.ERROR);
        assertThat(persisted.artifactId()).isNull();
        assertThat(persisted.reportId()).isNull();
        verify(store, times(1)).upload(any());
        verifyNoInteractions(analysis);
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {
            "DEPENDENCY_UNAVAILABLE", "DEPENDENCY_TIMEOUT", "DEPENDENCY_BAD_RESPONSE", "SERVICE_BUSY"
    })
    @DisplayName("Сбой Analyze сохраняет артефакт, код ошибки и не повторяет POST")
    void recordsAnalysisFailure(ErrorCode code) {
        when(store.upload(any())).thenReturn(artifact());
        when(analysis.analyze(any())).thenThrow(new RemoteServiceException(RemoteService.ANALYSIS, code, true, null));

        var failure = assertThrows(SubmissionProcessingException.class,
                () -> service.submit(METADATA, upload("work.zip"), 1));

        assertThat(failure.getCode()).isEqualTo(code);
        var persisted = registry.get(failure.getSubmissionId());
        assertThat(persisted.status()).isEqualTo(SubmissionStatus.ERROR);
        assertThat(persisted.artifactId()).isEqualTo(ARTIFACT_ID);
        assertThat(persisted.reportId()).isNull();
        verify(analysis, times(1)).analyze(any());
    }

    @Test
    @DisplayName("Внутренний 404 Analyze не превращается в 404 существующей сдачи")
    void treatsInternalNotFoundAsBadResponse() {
        when(store.upload(any())).thenReturn(artifact());
        when(analysis.analyze(any())).thenThrow(
                new RemoteServiceException(RemoteService.ANALYSIS, ErrorCode.NOT_FOUND, false, null));

        var failure = assertThrows(SubmissionProcessingException.class,
                () -> service.submit(METADATA, upload("work.zip"), 1));

        assertThat(failure.getCode()).isEqualTo(ErrorCode.DEPENDENCY_BAD_RESPONSE);
        assertThat(registry.get(failure.getSubmissionId()).artifactId()).isEqualTo(ARTIFACT_ID);
    }

    @Test
    @DisplayName("Превышение фактического размера при streaming сохраняет 413 и ERROR")
    void recordsStreamingLimitFailure() {
        when(store.upload(any())).thenThrow(new ArtifactUploadException(ErrorCode.PAYLOAD_TOO_LARGE, null));
        var failure = assertThrows(SubmissionProcessingException.class,
                () -> service.submit(METADATA, upload("work.zip"), 1));
        assertThat(failure.getCode()).isEqualTo(ErrorCode.PAYLOAD_TOO_LARGE);
        assertThat(registry.get(failure.getSubmissionId()).status()).isEqualTo(SubmissionStatus.ERROR);
        verifyNoInteractions(analysis);
    }

    @Test
    @DisplayName("Неожиданная ошибка после регистрации не теряет сдачу")
    void recordsUnexpectedFailure() {
        when(store.upload(any())).thenThrow(new IllegalStateException("private diagnostic"));
        var failure = assertThrows(SubmissionProcessingException.class,
                () -> service.submit(METADATA, upload("work.zip"), 1));
        assertThat(failure.getCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(registry.get(failure.getSubmissionId()).status()).isEqualTo(SubmissionStatus.ERROR);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", ".", "..", "a/b", "a\\b", "a;b", "hw\n3"})
    @DisplayName("Недопустимый assignmentId отклоняется до регистрации и HTTP")
    void rejectsInvalidAssignment(String assignment) {
        rejectsBeforeRegistration(new SubmissionMetadata("student", assignment), "work.zip", 1, ErrorCode.INVALID_REQUEST);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "student\n1", "student\u007f1"})
    void rejectsInvalidStudent(String student) {
        rejectsBeforeRegistration(new SubmissionMetadata(student, "hw-3"), "work.zip", 1, ErrorCode.INVALID_REQUEST);
    }

    @Test
    void rejectsMissingOrTooLongMetadata() {
        rejectsBeforeRegistration(null, "work.zip", 1, ErrorCode.INVALID_REQUEST);
        rejectsBeforeRegistration(new SubmissionMetadata("s".repeat(129), "hw-3"), "work.zip", 1, ErrorCode.INVALID_REQUEST);
        rejectsBeforeRegistration(new SubmissionMetadata("student", "a".repeat(129)), "work.zip", 1, ErrorCode.INVALID_REQUEST);
    }

    @ParameterizedTest
    @ValueSource(strings = {"work.rar", "work.java", "work.zip.exe", "work"})
    void rejectsUnsupportedExtension(String filename) {
        rejectsBeforeRegistration(METADATA, filename, 1, ErrorCode.UNSUPPORTED_FILE_TYPE);
    }

    @Test
    void rejectsInvalidSizeBeforeRegistration() {
        rejectsBeforeRegistration(METADATA, "work.zip", -1, ErrorCode.INVALID_REQUEST);
        rejectsBeforeRegistration(METADATA, "work.zip", 4097, ErrorCode.PAYLOAD_TOO_LARGE);
    }

    @Test
    @DisplayName("Оркестратор запрещено вызывать внутри внешней транзакции")
    void rejectsOuterTransaction() {
        var transaction = new TransactionTemplate(transactions);
        assertThatThrownBy(() -> transaction.executeWithoutResult(
                ignored -> service.submit(METADATA, upload("work.zip"), 1)))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(repository.count()).isZero();
        verifyNoInteractions(store, analysis);
    }

    private void rejectsBeforeRegistration(SubmissionMetadata metadata, String filename, long size, ErrorCode code) {
        var failure = assertThrows(InvalidSubmissionException.class, () -> service.submit(metadata, upload(filename), size));
        assertThat(failure.getCode()).isEqualTo(code);
        assertThat(failure.getViolations()).isNotEmpty();
        assertThat(repository.count()).isZero();
        verifyNoInteractions(store, analysis);
    }

    private static ArtifactUpload upload(String filename) {
        return new ArtifactUpload(filename, "application/zip", new ByteArrayInputStream(new byte[]{1}));
    }

    private static ArtifactResponse artifact() {
        return new ArtifactResponse(ARTIFACT_ID, "work.zip", "application/zip", 1, Instant.now());
    }

    private static BuildReportResponse report(AnalysisRequest request, BuildStatus status) {
        return new BuildReportResponse(UUID.randomUUID(), request.submissionId(), request.artifactId(), request.metadata(),
                Instant.now(), status, List.of(new CheckResult("ZIP_VALID",
                status == BuildStatus.PASSED ? CheckStatus.PASSED : CheckStatus.FAILED, "Результат проверки")));
    }
}
