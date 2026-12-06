package ru.hse.vyshbuild.gateway.service;

import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.stereotype.Component;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.error.FieldViolation;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.gateway.client.ArtifactUpload;
import ru.hse.vyshbuild.gateway.config.ServiceClientProperties;

@Component
public class SubmissionValidator {
    private final Validator validator;
    private final long maxUploadSize;

    public SubmissionValidator(Validator validator, ServiceClientProperties properties) {
        this.validator = validator;
        maxUploadSize = properties.maxUploadSize().toBytes();
    }

    public void validate(SubmissionMetadata metadata, ArtifactUpload upload, long size) {
        Objects.requireNonNull(upload, "upload");
        var violations = new ArrayList<FieldViolation>();
        if (metadata == null) {
            violations.add(new FieldViolation("metadata", "Обязательная часть запроса отсутствует"));
        } else {
            validator.validate(metadata).forEach(violation -> violations.add(
                    new FieldViolation(violation.getPropertyPath().toString(), violation.getMessage())));
            if (metadata.studentId() != null && metadata.studentId().codePoints().anyMatch(Character::isISOControl)) {
                violations.add(new FieldViolation("studentId", "Управляющие символы не допускаются"));
            }
            var assignment = metadata.assignmentId();
            // Идентификатор впоследствии используется в URL получения отчётов по заданию.
            if (assignment != null && unsafeAssignment(assignment)) {
                violations.add(new FieldViolation("assignmentId", "Идентификатор должен быть безопасным сегментом URL"));
            }
        }
        if (size < 0) {
            violations.add(new FieldViolation("file", "Размер файла должен быть известен"));
        }
        if (!violations.isEmpty()) {
            throw new InvalidSubmissionException(ErrorCode.INVALID_REQUEST, violations);
        }
        if (size > maxUploadSize) {
            throw new InvalidSubmissionException(ErrorCode.PAYLOAD_TOO_LARGE,
                    List.of(new FieldViolation("file", "Размер файла превышает допустимый лимит")));
        }
        if (!upload.filename().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw new InvalidSubmissionException(ErrorCode.UNSUPPORTED_FILE_TYPE,
                    List.of(new FieldViolation("file", "Поддерживаются только ZIP-архивы с расширением .zip")));
        }
        // Содержимое, в том числе пустой или повреждённый ZIP, проверяет только Analyze.
    }

    public void validateAssignment(String assignmentId) {
        if (assignmentId == null || assignmentId.isBlank() || assignmentId.length() > 128 || unsafeAssignment(assignmentId)) {
            throw new InvalidSubmissionException(ErrorCode.INVALID_REQUEST,
                    List.of(new FieldViolation("assignmentId", "Ожидается безопасный идентификатор длиной от 1 до 128 символов")));
        }
    }

    private boolean unsafeAssignment(String assignment) {
        return assignment.equals(".") || assignment.equals("..")
                || assignment.indexOf('/') >= 0 || assignment.indexOf('\\') >= 0 || assignment.indexOf(';') >= 0
                || assignment.codePoints().anyMatch(Character::isISOControl);
    }
}
