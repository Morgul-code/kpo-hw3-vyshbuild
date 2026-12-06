package ru.hse.vyshbuild.gateway.service;

import java.util.UUID;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.gateway.client.ArtifactUploadException;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;

public class SubmissionProcessingException extends RuntimeException {
    private final UUID submissionId;
    private final ErrorCode code;

    public SubmissionProcessingException(UUID submissionId, RuntimeException cause) {
        super("Submission processing failed: " + submissionId, cause);
        this.submissionId = submissionId;
        code = switch (cause) {
            case RemoteServiceException remote -> switch (remote.getCode()) {
                case DEPENDENCY_TIMEOUT, DEPENDENCY_UNAVAILABLE, DEPENDENCY_BAD_RESPONSE,
                     SERVICE_BUSY, PAYLOAD_TOO_LARGE -> remote.getCode();
                // Запрос к сервису построил Gateway, а не внешний пользователь.
                default -> ErrorCode.DEPENDENCY_BAD_RESPONSE;
            };
            case ArtifactUploadException upload -> upload.getCode();
            default -> ErrorCode.INTERNAL_ERROR;
        };
    }

    public UUID getSubmissionId() {
        return submissionId;
    }

    public ErrorCode getCode() {
        return code;
    }
}
