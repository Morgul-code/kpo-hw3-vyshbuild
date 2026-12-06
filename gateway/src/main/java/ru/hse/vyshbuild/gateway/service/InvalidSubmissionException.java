package ru.hse.vyshbuild.gateway.service;

import java.util.List;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.error.FieldViolation;

public class InvalidSubmissionException extends RuntimeException {
    private final ErrorCode code;
    private final List<FieldViolation> violations;

    public InvalidSubmissionException(ErrorCode code, List<FieldViolation> violations) {
        super("Invalid submission: " + code);
        this.code = code;
        this.violations = List.copyOf(violations);
    }

    public ErrorCode getCode() {
        return code;
    }

    public List<FieldViolation> getViolations() {
        return violations;
    }
}
