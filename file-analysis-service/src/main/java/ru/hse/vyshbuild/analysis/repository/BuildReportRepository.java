package ru.hse.vyshbuild.analysis.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.hse.vyshbuild.analysis.domain.BuildReportEntity;

public interface BuildReportRepository extends JpaRepository<BuildReportEntity, UUID> {
    @Override
    @EntityGraph(attributePaths = "checks")
    Optional<BuildReportEntity> findById(UUID id);

    @EntityGraph(attributePaths = "checks")
    Optional<BuildReportEntity> findBySubmissionId(UUID submissionId);

    @EntityGraph(attributePaths = "checks")
    List<BuildReportEntity> findAllByAssignmentIdOrderByCompletedAtAscIdAsc(String assignmentId);
}
