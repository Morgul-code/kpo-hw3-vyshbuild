package ru.hse.vyshbuild.analysis.repository;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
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
import ru.hse.vyshbuild.analysis.domain.BuildReportEntity;
import ru.hse.vyshbuild.analysis.domain.ReportCheck;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
class BuildReportRepositoryTest {
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00.123456789Z");

    @Autowired
    private BuildReportRepository repository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Отчёт, порядок проверок и точность времени сохраняются после чтения из БД")
    void persistsReportAndOrderedChecks() {
        var saved = repository.saveAndFlush(report(UUID.randomUUID(), UUID.randomUUID(), "ДЗ-3", TIME));
        var id = saved.getId();
        entityManager.clear();

        var loaded = repository.findById(id).orElseThrow();

        assertThat(loaded.getSubmissionId()).isEqualTo(saved.getSubmissionId());
        assertThat(loaded.getArtifactId()).isEqualTo(saved.getArtifactId());
        assertThat(loaded.getCompletedAt()).isEqualTo(TIME);
        assertThat(loaded.getStatus()).isEqualTo(BuildStatus.PASSED);
        assertThat(loaded.getChecks()).extracting(ReportCheck::getCode).containsExactly("ZIP_VALID", "JAVA_SOURCES");
        assertThat(loaded.getChecks()).extracting(ReportCheck::getStatus)
                .containsExactly(CheckStatus.PASSED, CheckStatus.SKIPPED);
        assertThat(loaded.getChecks().getFirst().getMessage()).isEqualTo("Архив читается");
        assertThat(repository.findBySubmissionId(saved.getSubmissionId()).orElseThrow().getId()).isEqualTo(id);
    }

    @Test
    @DisplayName("Одна сдача не может получить два отчёта, даже с разными артефактами")
    void enforcesOneReportPerSubmission() {
        var submission = UUID.randomUUID();
        repository.saveAndFlush(report(submission, UUID.randomUUID(), "ДЗ-3", TIME));

        assertThatThrownBy(() -> repository.saveAndFlush(report(submission, UUID.randomUUID(), "ДЗ-3", TIME)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("Разные сдачи могут ссылаться на один артефакт; отчёты фильтруются и сортируются по заданию")
    void filtersAndOrdersReports() {
        var artifact = UUID.randomUUID();
        var later = repository.save(report(UUID.randomUUID(), artifact, "ДЗ-3", TIME.plusSeconds(1)));
        repository.save(report(UUID.randomUUID(), artifact, "ДЗ-2", TIME));
        var earlier = repository.save(report(UUID.randomUUID(), artifact, "ДЗ-3", TIME));
        repository.flush();
        entityManager.clear();

        var reports = repository.findAllByAssignmentIdOrderByCompletedAtAscIdAsc("ДЗ-3");

        assertThat(reports).extracting(BuildReportEntity::getId).containsExactly(earlier.getId(), later.getId());
        assertThat(reports).allSatisfy(report -> assertThat(report.getChecks()).hasSize(2));
        assertThat(repository.findAllByAssignmentIdOrderByCompletedAtAscIdAsc("unknown")).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("invalidReportRows")
    @DisplayName("БД защищает обязательные поля, длину метаданных и допустимые статусы отчёта")
    void rejectsInvalidReportRows(
            UUID submission, UUID artifact, String student, String assignment, Instant completed, String status
    ) {
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO build_reports (id, submission_id, artifact_id, student_id, assignment_id, completed_at, status)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), submission, artifact, student, assignment,
                completed == null ? null : completed.atOffset(ZoneOffset.UTC), status
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    static Stream<Arguments> invalidReportRows() {
        var submission = UUID.randomUUID();
        var artifact = UUID.randomUUID();
        return Stream.of(
                Arguments.of(null, artifact, "student-1", "ДЗ-3", TIME, "PASSED"),
                Arguments.of(submission, null, "student-1", "ДЗ-3", TIME, "PASSED"),
                Arguments.of(submission, artifact, null, "ДЗ-3", TIME, "PASSED"),
                Arguments.of(submission, artifact, " ", "ДЗ-3", TIME, "PASSED"),
                Arguments.of(submission, artifact, "a".repeat(129), "ДЗ-3", TIME, "PASSED"),
                Arguments.of(submission, artifact, "student-1", null, TIME, "PASSED"),
                Arguments.of(submission, artifact, "student-1", " ", TIME, "PASSED"),
                Arguments.of(submission, artifact, "student-1", "a".repeat(129), TIME, "PASSED"),
                Arguments.of(submission, artifact, "student-1", "ДЗ-3", null, "PASSED"),
                Arguments.of(submission, artifact, "student-1", "ДЗ-3", TIME, null),
                Arguments.of(submission, artifact, "student-1", "ДЗ-3", TIME, "ERROR")
        );
    }

    @ParameterizedTest
    @MethodSource("invalidCheckRows")
    @DisplayName("БД запрещает неверные проверки, повтор кода и повтор позиции в отчёте")
    void rejectsInvalidCheckRows(Integer order, String code, String status, String message) {
        var saved = repository.saveAndFlush(report(UUID.randomUUID(), UUID.randomUUID(), "ДЗ-3", TIME));

        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO report_checks (report_id, check_order, check_code, status, message) VALUES (?, ?, ?, ?, ?)
                """, saved.getId(), order, code, status, message
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    static Stream<Arguments> invalidCheckRows() {
        return Stream.of(
                Arguments.of(null, "EXTRA", "PASSED", "OK"),
                Arguments.of(-1, "EXTRA", "PASSED", "OK"),
                Arguments.of(0, "EXTRA", "PASSED", "OK"),
                Arguments.of(2, null, "PASSED", "OK"),
                Arguments.of(2, " ", "PASSED", "OK"),
                Arguments.of(2, "a".repeat(129), "PASSED", "OK"),
                Arguments.of(2, "ZIP_VALID", "PASSED", "OK"),
                Arguments.of(2, "EXTRA", null, "OK"),
                Arguments.of(2, "EXTRA", "UNKNOWN", "OK"),
                Arguments.of(2, "EXTRA", "PASSED", null),
                Arguments.of(2, "EXTRA", "PASSED", " "),
                Arguments.of(2, "EXTRA", "PASSED", "a".repeat(2001))
        );
    }

    @Test
    @DisplayName("Проверка не может ссылаться на отсутствующий отчёт")
    void enforcesLocalForeignKey() {
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO report_checks (report_id, check_order, check_code, status, message)
                VALUES (?, 0, 'EXTRA', 'PASSED', 'OK')
                """, UUID.randomUUID()
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("Удаление отчёта не оставляет принадлежащие ему проверки")
    void cascadesCheckDeletion() {
        var saved = repository.saveAndFlush(report(UUID.randomUUID(), UUID.randomUUID(), "ДЗ-3", TIME));

        jdbcTemplate.update("DELETE FROM build_reports WHERE id = ?", saved.getId());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM report_checks", Long.class)).isZero();
    }

    private static BuildReportEntity report(UUID submission, UUID artifact, String assignment, Instant time) {
        return new BuildReportEntity(submission, artifact, "студент-1", assignment, time, List.of(
                new ReportCheck("ZIP_VALID", CheckStatus.PASSED, "Архив читается"),
                new ReportCheck("JAVA_SOURCES", CheckStatus.SKIPPED, "Проверка ещё не запускалась")
        ));
    }
}
