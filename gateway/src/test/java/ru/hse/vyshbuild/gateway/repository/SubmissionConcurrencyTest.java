package ru.hse.vyshbuild.gateway.repository;

import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.OptimisticLockException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.domain.SubmissionEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.datasource.url=jdbc:h2:mem:submission-concurrency-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"
)
@ActiveProfiles("test")
class SubmissionConcurrencyTest {
    @Autowired
    private SubmissionRepository repository;

    @Autowired
    private EntityManagerFactory factory;

    @AfterEach
    void cleanUp() {
        repository.deleteAll();
    }

    @Test
    @DisplayName("Устаревшая версия сдачи не может затереть уже сохранённое конкурентное изменение")
    void preventsLostUpdate() {
        var id = repository.saveAndFlush(new SubmissionEntity("student-1", "ДЗ-3", Instant.now())).getId();
        var firstArtifact = UUID.randomUUID();

        try (var first = factory.createEntityManager(); var second = factory.createEntityManager()) {
            first.getTransaction().begin();
            second.getTransaction().begin();
            try {
                var firstCopy = first.find(SubmissionEntity.class, id);
                var secondCopy = second.find(SubmissionEntity.class, id);
                firstCopy.markStored(firstArtifact);
                first.getTransaction().commit();

                secondCopy.markStored(UUID.randomUUID());
                assertThatThrownBy(second::flush).isInstanceOf(OptimisticLockException.class);
            } finally {
                if (first.getTransaction().isActive()) {
                    first.getTransaction().rollback();
                }
                if (second.getTransaction().isActive()) {
                    second.getTransaction().rollback();
                }
            }
        }

        var persisted = repository.findById(id).orElseThrow();
        assertThat(persisted.getStatus()).isEqualTo(SubmissionStatus.STORED);
        assertThat(persisted.getArtifactId()).isEqualTo(firstArtifact);
        assertThat(persisted.getVersion()).isEqualTo(1);
    }
}
