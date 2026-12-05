package ru.hse.vyshbuild.gateway.repository;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.domain.SubmissionEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
class SubmissionRepositoryTest {
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00.123456789Z");
    private static final String INSERT = """
            INSERT INTO submissions (id, student_id, assignment_id, submitted_at, status, artifact_id, report_id, version)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """;

    @Autowired
    private SubmissionRepository repository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Сдача и ссылки читаются из БД после очистки persistence context")
    void persistsCompletedSubmission() {
        var submission = new SubmissionEntity("студент-1", "ДЗ-3", TIME);
        var artifactId = UUID.randomUUID();
        var reportId = UUID.randomUUID();
        submission.markStored(artifactId);
        submission.startAnalysis();
        submission.complete(reportId);
        var saved = repository.saveAndFlush(submission);
        var id = saved.getId();
        entityManager.clear();

        var loaded = repository.findById(id).orElseThrow();

        assertThat(loaded.getStudentId()).isEqualTo("студент-1");
        assertThat(loaded.getAssignmentId()).isEqualTo("ДЗ-3");
        assertThat(loaded.getSubmittedAt()).isEqualTo(TIME);
        assertThat(loaded.getStatus()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(loaded.getArtifactId()).isEqualTo(artifactId);
        assertThat(loaded.getReportId()).isEqualTo(reportId);
    }

    @Test
    @DisplayName("Запрос по заданию не смешивает задания и сортирует сдачи по времени")
    void filtersAndOrdersSubmissions() {
        var later = repository.save(new SubmissionEntity("student-1", "ДЗ-3", TIME.plusSeconds(1)));
        repository.save(new SubmissionEntity("student-2", "ДЗ-2", TIME));
        var earlier = repository.save(new SubmissionEntity("student-1", "ДЗ-3", TIME));
        repository.flush();
        entityManager.clear();

        var submissions = repository.findAllByAssignmentIdOrderBySubmittedAtAscIdAsc("ДЗ-3");

        assertThat(submissions).extracting(SubmissionEntity::getId).containsExactly(earlier.getId(), later.getId());
        assertThat(repository.findAllByAssignmentIdOrderBySubmittedAtAscIdAsc("unknown")).isEmpty();
    }

    @Test
    @DisplayName("Несколько сдач одного студента по одному заданию получают разные UUID")
    void permitsMultipleSubmissions() {
        var first = repository.saveAndFlush(new SubmissionEntity("student-1", "ДЗ-3", TIME));
        var second = repository.saveAndFlush(new SubmissionEntity("student-1", "ДЗ-3", TIME));

        assertThat(first.getId()).isNotEqualTo(second.getId());
        assertThat(repository.count()).isEqualTo(2);
    }

    @ParameterizedTest
    @MethodSource("invalidRows")
    @DisplayName("БД запрещает некорректные поля, состояния и несогласованные ссылки")
    void rejectsInvalidRows(String student, String assignment, String status, UUID artifact, UUID report, Long version) {
        assertThatThrownBy(() -> jdbcTemplate.update(
                INSERT, UUID.randomUUID(), student, assignment, TIME.atOffset(ZoneOffset.UTC),
                status, artifact, report, version
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    static Stream<Arguments> invalidRows() {
        var artifact = UUID.randomUUID();
        var report = UUID.randomUUID();
        return Stream.of(
                Arguments.of(null, "ДЗ-3", "RECEIVED", null, null, 0L),
                Arguments.of(" ", "ДЗ-3", "RECEIVED", null, null, 0L),
                Arguments.of("a".repeat(129), "ДЗ-3", "RECEIVED", null, null, 0L),
                Arguments.of("student-1", null, "RECEIVED", null, null, 0L),
                Arguments.of("student-1", " ", "RECEIVED", null, null, 0L),
                Arguments.of("student-1", "a".repeat(129), "RECEIVED", null, null, 0L),
                Arguments.of("student-1", "ДЗ-3", null, null, null, 0L),
                Arguments.of("student-1", "ДЗ-3", "UNKNOWN", null, null, 0L),
                Arguments.of("student-1", "ДЗ-3", "RECEIVED", null, null, null),
                Arguments.of("student-1", "ДЗ-3", "RECEIVED", null, null, -1L),
                Arguments.of("student-1", "ДЗ-3", "RECEIVED", artifact, null, 0L),
                Arguments.of("student-1", "ДЗ-3", "RECEIVED", null, report, 0L),
                Arguments.of("student-1", "ДЗ-3", "STORED", null, null, 0L),
                Arguments.of("student-1", "ДЗ-3", "STORED", artifact, report, 0L),
                Arguments.of("student-1", "ДЗ-3", "ANALYZING", null, null, 0L),
                Arguments.of("student-1", "ДЗ-3", "ANALYZING", artifact, report, 0L),
                Arguments.of("student-1", "ДЗ-3", "COMPLETED", null, report, 0L),
                Arguments.of("student-1", "ДЗ-3", "COMPLETED", artifact, null, 0L),
                Arguments.of("student-1", "ДЗ-3", "ERROR", artifact, report, 0L)
        );
    }
}
