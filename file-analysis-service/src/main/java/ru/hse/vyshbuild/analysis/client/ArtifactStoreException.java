package ru.hse.vyshbuild.analysis.client;

import java.util.Objects;

public class ArtifactStoreException extends RuntimeException {
    public enum Reason {
        NOT_FOUND,
        UNAVAILABLE,
        TIMEOUT,
        BAD_RESPONSE
    }

    private final Reason reason;

    public ArtifactStoreException(Reason reason, String message) {
        this(reason, message, null);
    }

    public ArtifactStoreException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public Reason getReason() {
        return reason;
    }
}
