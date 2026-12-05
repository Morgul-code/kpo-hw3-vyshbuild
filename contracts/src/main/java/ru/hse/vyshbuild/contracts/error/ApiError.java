package ru.hse.vyshbuild.contracts.error;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record ApiError(
        ErrorCode code,
        String message,
        Instant timestamp,
        String path,
        // Для частичного результата: сдача уже учтена, но весь сценарий не завершён.
        UUID submissionId,
        List<FieldViolation> violations
) {
    public ApiError {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(path, "path");
        violations = List.copyOf(violations);
    }

    @JsonProperty(value = "status", access = JsonProperty.Access.READ_ONLY)
    public int status() {
        return code.httpStatus();
    }
}
