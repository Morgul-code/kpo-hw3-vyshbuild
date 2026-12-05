package ru.hse.vyshbuild.contracts.error;

public record FieldViolation(
        String field,
        String message
) {
}
