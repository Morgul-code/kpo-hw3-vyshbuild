package ru.hse.vyshbuild.gateway.repository;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.hse.vyshbuild.gateway.domain.SubmissionEntity;

public interface SubmissionRepository extends JpaRepository<SubmissionEntity, UUID> {
    List<SubmissionEntity> findAllByAssignmentIdOrderBySubmittedAtAscIdAsc(String assignmentId);
}
