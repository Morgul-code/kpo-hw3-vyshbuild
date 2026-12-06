package ru.hse.vyshbuild.contracts.error;

public enum ErrorCode {
    INVALID_REQUEST(400),
    NOT_FOUND(404),
    METHOD_NOT_ALLOWED(405),
    NOT_ACCEPTABLE(406),
    CONFLICT(409),
    PAYLOAD_TOO_LARGE(413),
    UNSUPPORTED_MEDIA_TYPE(415),
    UNSUPPORTED_FILE_TYPE(415),
    INTERNAL_ERROR(500),
    DEPENDENCY_BAD_RESPONSE(502),
    DEPENDENCY_UNAVAILABLE(503),
    SERVICE_BUSY(503),
    DEPENDENCY_TIMEOUT(504);

    private final int httpStatus;

    ErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
