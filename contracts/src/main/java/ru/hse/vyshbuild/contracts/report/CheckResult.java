package ru.hse.vyshbuild.contracts.report;

public record CheckResult(
        String code,
        CheckStatus status,
        String message
) {
}
