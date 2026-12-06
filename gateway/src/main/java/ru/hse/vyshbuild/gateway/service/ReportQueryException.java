package ru.hse.vyshbuild.gateway.service;

import java.util.UUID;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;

public class ReportQueryException extends RuntimeException {
    private final UUID submissionId;
    private final ErrorCode code;

    public ReportQueryException(UUID submissionId, RuntimeException cause) {
        super("Report query failed", cause);
        this.submissionId = submissionId;
        code = cause instanceof RemoteServiceException remote ? switch (remote.getCode()) {
            case DEPENDENCY_UNAVAILABLE, DEPENDENCY_TIMEOUT, DEPENDENCY_BAD_RESPONSE, SERVICE_BUSY -> remote.getCode();
            // Сдача и ссылка на отчёт уже известны Gateway: чужой 404 не означает отсутствие сдачи.
            default -> ErrorCode.DEPENDENCY_BAD_RESPONSE;
        } : ErrorCode.INTERNAL_ERROR;
    }

    public UUID getSubmissionId() {
        return submissionId;
    }

    public ErrorCode getCode() {
        return code;
    }
}
