package ru.hse.vyshbuild.gateway.client;

import java.util.Objects;
import ru.hse.vyshbuild.contracts.error.ErrorCode;

public class RemoteServiceException extends RuntimeException {
    private final RemoteService service;
    private final ErrorCode code;
    private final boolean outcomeUnknown;

    public RemoteServiceException(RemoteService service, ErrorCode code, boolean outcomeUnknown, Throwable cause) {
        super(service + " request failed: " + code, cause);
        this.service = Objects.requireNonNull(service, "service");
        this.code = Objects.requireNonNull(code, "code");
        this.outcomeUnknown = outcomeUnknown;
    }

    public RemoteService getService() {
        return service;
    }

    public ErrorCode getCode() {
        return code;
    }

    public boolean isOutcomeUnknown() {
        return outcomeUnknown;
    }
}
