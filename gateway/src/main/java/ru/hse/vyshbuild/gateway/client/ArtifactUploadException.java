package ru.hse.vyshbuild.gateway.client;

import ru.hse.vyshbuild.contracts.error.ErrorCode;

public class ArtifactUploadException extends RuntimeException {
    private final ErrorCode code;

    public ArtifactUploadException(ErrorCode code, Throwable cause) {
        super("Could not read local artifact upload: " + code, cause);
        this.code = code;
    }

    public ErrorCode getCode() {
        return code;
    }
}
