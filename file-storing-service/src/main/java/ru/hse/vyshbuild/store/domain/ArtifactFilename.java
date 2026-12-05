package ru.hse.vyshbuild.store.domain;

public record ArtifactFilename(String value) {
    public ArtifactFilename {
        if (value == null || value.isBlank() || value.length() > 255) {
            throw new IllegalArgumentException("Filename must contain between 1 and 255 characters");
        }
        if (value.equals(".") || value.equals("..")
                || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0 || value.indexOf(':') >= 0) {
            throw new IllegalArgumentException("Filename must not contain a path");
        }
        if (value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Filename must not contain control characters");
        }
    }
}
