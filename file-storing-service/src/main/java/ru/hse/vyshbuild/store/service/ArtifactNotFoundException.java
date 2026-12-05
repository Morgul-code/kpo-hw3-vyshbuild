package ru.hse.vyshbuild.store.service;

import java.util.UUID;

public class ArtifactNotFoundException extends RuntimeException {
    public ArtifactNotFoundException(UUID artifactId) {
        super("Artifact not found: " + artifactId);
    }
}
