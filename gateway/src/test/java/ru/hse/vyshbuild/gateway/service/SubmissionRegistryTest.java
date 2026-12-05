package ru.hse.vyshbuild.gateway.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.domain.SubmissionStateException;
import ru.hse.vyshbuild.gateway.repository.SubmissionRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.datasource.url=jdbc:h2:mem:submission-registry-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"
)
@ActiveProfiles("test")
class SubmissionRegistryTest {
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00.123456789Z");

    @Autowired
    private SubmissionRegistry registry;

    @Autowired
    private SubmissionRepository repository;

    @MockitoBean
    private Clock clock;

    @BeforeEach
    void fixTime() {
        when(clock.instant()).thenReturn(TIME);
    }

    @AfterEach
    void cleanUp() {
        repository.deleteAll();
    }

    @Test
    @DisplayName("Регистрация коммитит новую сдачу и использует внедрённый Clock")
    void registersSubmission() {
        var metadata = new SubmissionMetadata("студент-1", "ДЗ-3");

        var response = registry.register(metadata);

        assertThat(response.submissionId()).isNotNull();
        assertThat(response.metadata()).isEqualTo(metadata);
        assertThat(response.submittedAt()).isEqualTo(TIME);
        assertThat(response.status()).isEqualTo(SubmissionStatus.RECEIVED);
        assertThat(response.artifactId()).isNull();
        assertThat(response.reportId()).isNull();
        assertThat(registry.get(response.submissionId())).isEqualTo(response);
    }

    @Test
    @DisplayName("Каждый переход состояния сохраняется отдельным вызовом реестра")
    void persistsLifecycleTransitions() {
        var id = registry.register(new SubmissionMetadata("student-1", "ДЗ-3")).submissionId();
        var artifactId = UUID.randomUUID();
        var reportId = UUID.randomUUID();

        assertThat(registry.markStored(id, artifactId).status()).isEqualTo(SubmissionStatus.STORED);
        assertThat(registry.get(id).artifactId()).isEqualTo(artifactId);
        assertThat(registry.startAnalysis(id).status()).isEqualTo(SubmissionStatus.ANALYZING);
        var completed = registry.complete(id, reportId);

        assertThat(completed.status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(completed.reportId()).isEqualTo(reportId);
        assertThat(registry.get(id)).isEqualTo(completed);
        assertThat(repository.findById(id).orElseThrow().getVersion()).isEqualTo(3);
    }

    @Test
    @DisplayName("Техническая ошибка сохраняет ссылку на уже загруженный артефакт")
    void retainsArtifactOnFailure() {
        var id = registry.register(new SubmissionMetadata("student-1", "ДЗ-3")).submissionId();
        var artifactId = UUID.randomUUID();
        registry.markStored(id, artifactId);
        registry.startAnalysis(id);

        var failed = registry.fail(id);

        assertThat(failed.status()).isEqualTo(SubmissionStatus.ERROR);
        assertThat(failed.artifactId()).isEqualTo(artifactId);
        assertThat(failed.reportId()).isNull();
        assertThat(registry.fail(id)).isEqualTo(failed);
        assertThat(registry.get(id)).isEqualTo(failed);
    }

    @Test
    @DisplayName("Невалидный переход откатывается, состояние в БД остаётся прежним")
    void rollsBackInvalidTransition() {
        var received = registry.register(new SubmissionMetadata("student-1", "ДЗ-3"));

        assertThatThrownBy(() -> registry.complete(received.submissionId(), UUID.randomUUID()))
                .isInstanceOf(SubmissionStateException.class);

        assertThat(registry.get(received.submissionId())).isEqualTo(received);
    }

    @Test
    @DisplayName("Все операции с неизвестной сдачей возвращают прикладное исключение")
    void rejectsUnknownSubmission() {
        var id = UUID.randomUUID();
        List<ThrowingCallable> operations = List.of(
                () -> registry.get(id),
                () -> registry.markStored(id, UUID.randomUUID()),
                () -> registry.startAnalysis(id),
                () -> registry.complete(id, UUID.randomUUID()),
                () -> registry.fail(id)
        );

        operations.forEach(operation ->
                assertThatThrownBy(operation).isInstanceOf(SubmissionNotFoundException.class));
    }

    @Test
    @DisplayName("Список по заданию содержит повторные сдачи и не раскрывает изменяемые сущности")
    void listsAssignmentSubmissions() {
        var first = registry.register(new SubmissionMetadata("student-1", "ДЗ-3"));
        var second = registry.register(new SubmissionMetadata("student-1", "ДЗ-3"));
        registry.register(new SubmissionMetadata("student-1", "ДЗ-2"));

        var responses = registry.listByAssignment("ДЗ-3");

        assertThat(responses).containsExactlyInAnyOrder(first, second);
        assertThat(registry.listByAssignment("unknown")).isEmpty();
        assertThatThrownBy(responses::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("Невалидные метаданные не создают запись, пустое задание нельзя передать в поиск")
    void rejectsInvalidMetadata() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> registry.register(new SubmissionMetadata(" ", "ДЗ-3")));
        assertThatIllegalArgumentException().isThrownBy(() -> registry.listByAssignment(" "));
        assertThat(repository.count()).isZero();
    }
}
