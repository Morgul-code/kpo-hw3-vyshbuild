package ru.hse.vyshbuild.analysis.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.util.Objects;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

@Embeddable
public class ReportCheck {
    @Column(name = "check_code", nullable = false, updatable = false, length = 128)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private CheckStatus status;

    @Column(nullable = false, updatable = false, length = 2000)
    private String message;

    protected ReportCheck() {
    }

    public ReportCheck(String code, CheckStatus status, String message) {
        this.code = requireText(code, "code", 128);
        this.status = Objects.requireNonNull(status, "status");
        this.message = requireText(message, "message", 2000);
    }

    public String getCode() {
        return code;
    }

    public CheckStatus getStatus() {
        return status;
    }

    public String getMessage() {
        return message;
    }

    private static String requireText(String value, String field, int limit) {
        if (value == null || value.isBlank() || value.length() > limit) {
            throw new IllegalArgumentException(field + " must contain between 1 and " + limit + " characters");
        }
        return value;
    }
}
