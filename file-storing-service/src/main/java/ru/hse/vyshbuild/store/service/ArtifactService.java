package ru.hse.vyshbuild.store.service;

import java.io.InputStream;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.store.domain.ArtifactEntity;
import ru.hse.vyshbuild.store.domain.ArtifactFilename;
import ru.hse.vyshbuild.store.repository.ArtifactRepository;
import ru.hse.vyshbuild.store.storage.FileStorage;
import ru.hse.vyshbuild.store.storage.FileStorageException;

@Service
public class ArtifactService {
    private static final Logger log = LoggerFactory.getLogger(ArtifactService.class);

    private final ArtifactRepository repository;
    private final FileStorage storage;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public ArtifactService(
            ArtifactRepository repository, FileStorage storage, Clock clock, PlatformTransactionManager manager
    ) {
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
        transactions = new TransactionTemplate(manager);
        // Результат возвращается только после завершения собственной транзакции.
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public ArtifactResponse store(String filename, String contentType, InputStream content) {
        var originalFilename = new ArtifactFilename(filename).value();
        var normalizedContentType = normalizeContentType(contentType);
        // Потенциально медленное чтение загрузки не удерживает транзакцию БД.
        try (var staged = storage.stage(content)) {
            return transactions.execute(status -> {
                var artifact = repository.saveAndFlush(new ArtifactEntity(
                        originalFilename, normalizedContentType, staged.size(), clock.instant()
                ));
                staged.commit(artifact.getId());
                registerRollbackCleanup(artifact.getId());
                // Ошибка закрытия ресурса тоже должна случиться до коммита БД.
                staged.close();
                return toResponse(artifact);
            });
        }
    }

    public ArtifactResponse get(UUID artifactId) {
        return toResponse(find(artifactId));
    }

    public ArtifactDownload open(UUID artifactId) {
        var metadata = get(artifactId);
        try {
            return new ArtifactDownload(metadata, storage.open(artifactId));
        } catch (FileStorageException exception) {
            if (exception.getReason() == FileStorageException.Reason.NOT_FOUND) {
                throw new FileStorageException(
                        FileStorageException.Reason.IO_ERROR,
                        "Artifact metadata exists but its file is missing",
                        exception
                );
            }
            throw exception;
        }
    }

    private ArtifactEntity find(UUID artifactId) {
        return repository.findById(artifactId).orElseThrow(() -> new ArtifactNotFoundException(artifactId));
    }

    private void registerRollbackCleanup(UUID artifactId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try {
                        storage.delete(artifactId);
                    } catch (RuntimeException exception) {
                        log.error("Could not remove artifact {} after database rollback", artifactId, exception);
                    }
                } else if (status == STATUS_UNKNOWN) {
                    log.error("Database commit outcome is unknown for artifact {}; file retained", artifactId);
                }
            }
        });
    }

    private static String normalizeContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }
        if (contentType.length() > 255 || contentType.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid content type");
        }
        var mediaType = MediaType.parseMediaType(contentType);
        if (mediaType.isWildcardType() || mediaType.isWildcardSubtype()) {
            throw new IllegalArgumentException("Content type must not contain a wildcard");
        }
        return mediaType.toString();
    }

    private static ArtifactResponse toResponse(ArtifactEntity artifact) {
        return new ArtifactResponse(
                artifact.getId(),
                artifact.getOriginalFilename(),
                artifact.getContentType(),
                artifact.getSize(),
                artifact.getStoredAt()
        );
    }
}
