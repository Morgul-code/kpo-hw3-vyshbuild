package ru.hse.vyshbuild.analysis.archive;

import java.util.Objects;

public class ArchiveException extends RuntimeException {
    public enum Reason {
        INVALID_ZIP,
        UNSAFE_PATH,
        UNSUPPORTED_ENTRY,
        LIMIT_EXCEEDED
    }

    private final Reason reason;

    public ArchiveException(Reason reason, String message) {
        this(reason, message, null);
    }

    public ArchiveException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public Reason getReason() {
        return reason;
    }
}
