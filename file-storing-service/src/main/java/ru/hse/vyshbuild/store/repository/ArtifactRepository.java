package ru.hse.vyshbuild.store.repository;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.hse.vyshbuild.store.domain.ArtifactEntity;

public interface ArtifactRepository extends JpaRepository<ArtifactEntity, UUID> {
}
