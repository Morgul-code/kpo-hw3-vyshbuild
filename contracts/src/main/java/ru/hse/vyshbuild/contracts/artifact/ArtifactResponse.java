package ru.hse.vyshbuild.contracts.artifact;

import java.time.Instant;
import java.util.UUID;

public record ArtifactResponse(
        UUID artifactId,
        String originalFilename,
        String contentType,
        long size,
        Instant storedAt
) {
}
