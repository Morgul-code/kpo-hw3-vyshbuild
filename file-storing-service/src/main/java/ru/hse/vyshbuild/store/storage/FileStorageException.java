package ru.hse.vyshbuild.store.storage;

import java.util.Objects;

public class FileStorageException extends RuntimeException {
    public enum Reason {
        NOT_FOUND,
        ALREADY_EXISTS,
        TOO_LARGE,
        IO_ERROR
    }

    private final Reason reason;

    public FileStorageException(Reason reason, String message) {
        this(reason, message, null);
    }

    public FileStorageException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public Reason getReason() {
        return reason;
    }
}
