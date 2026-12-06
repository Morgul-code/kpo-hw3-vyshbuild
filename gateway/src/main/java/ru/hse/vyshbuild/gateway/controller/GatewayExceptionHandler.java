package ru.hse.vyshbuild.gateway.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.error.FieldViolation;
import ru.hse.vyshbuild.gateway.service.InvalidSubmissionException;
import ru.hse.vyshbuild.gateway.service.ReportQueryException;
import ru.hse.vyshbuild.gateway.service.SubmissionConflictException;
import ru.hse.vyshbuild.gateway.service.SubmissionNotFoundException;
import ru.hse.vyshbuild.gateway.service.SubmissionProcessingException;

@RestControllerAdvice
public class GatewayExceptionHandler extends ResponseEntityExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);
    private final Clock clock;

    public GatewayExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(SubmissionNotFoundException.class)
    public ResponseEntity<Object> notFound(SubmissionNotFoundException exception, HttpServletRequest request) {
        return error(ErrorCode.NOT_FOUND, request.getRequestURI(), null, List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(InvalidSubmissionException.class)
    public ResponseEntity<Object> invalidSubmission(InvalidSubmissionException exception, HttpServletRequest request) {
        return error(exception.getCode(), request.getRequestURI(), null, exception.getViolations(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(SubmissionConflictException.class)
    public ResponseEntity<Object> retryConflict(SubmissionConflictException exception, HttpServletRequest request) {
        var detail = switch (exception.getReason()) {
            case IN_PROGRESS -> "Сдача уже обрабатывается; дождитесь завершения текущего запроса";
            case ARTIFACT_UNKNOWN -> "UUID сохранённого артефакта неизвестен; требуется новая сдача с файлом";
            case REPORT_NOT_READY -> "Сдача ещё не завершена; проверьте её состояние и при необходимости вызовите retry";
        };
        return error(ErrorCode.CONFLICT, request.getRequestURI(), exception.getSubmissionId(),
                List.of(new FieldViolation("submissionId", detail)), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(SubmissionProcessingException.class)
    public ResponseEntity<Object> processingFailure(SubmissionProcessingException exception, HttpServletRequest request) {
        log.warn("Submission {} processing failed: {}", exception.getSubmissionId(), exception.getCode(), exception);
        return error(exception.getCode(), request.getRequestURI(), exception.getSubmissionId(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(ReportQueryException.class)
    public ResponseEntity<Object> reportFailure(ReportQueryException exception, HttpServletRequest request) {
        log.warn("Report query failed: {}", exception.getCode(), exception);
        return error(exception.getCode(), request.getRequestURI(), exception.getSubmissionId(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler({IllegalArgumentException.class, MultipartException.class})
    public ResponseEntity<Object> invalidRequest(Exception exception, HttpServletRequest request) {
        return error(ErrorCode.INVALID_REQUEST, request.getRequestURI(), null, List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpectedFailure(
            Exception exception, HttpServletRequest request, HttpServletResponse response
    ) {
        log.error("Unexpected Gateway request failure", exception);
        if (response.isCommitted()) {
            return null;
        }
        response.reset();
        return error(ErrorCode.INTERNAL_ERROR, request.getRequestURI(), null, List.of(), HttpHeaders.EMPTY);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request
    ) {
        var servlet = (ServletWebRequest) request;
        if (servlet.getResponse() != null && servlet.getResponse().isCommitted()) {
            return null;
        }
        var code = switch (status.value()) {
            case 400 -> ErrorCode.INVALID_REQUEST;
            case 404 -> ErrorCode.NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 406 -> ErrorCode.NOT_ACCEPTABLE;
            case 413 -> ErrorCode.PAYLOAD_TOO_LARGE;
            case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            default -> ErrorCode.INTERNAL_ERROR;
        };
        List<FieldViolation> violations = switch (exception) {
            case MissingServletRequestPartException missing ->
                    List.of(new FieldViolation(missing.getRequestPartName(), "Обязательная часть запроса отсутствует"));
            case MethodArgumentTypeMismatchException mismatch ->
                    List.of(new FieldViolation(mismatch.getName(), "Некорректное значение параметра"));
            case MethodArgumentNotValidException invalid -> invalid.getBindingResult().getFieldErrors().stream()
                    .map(field -> new FieldViolation(field.getField(), field.getDefaultMessage())).toList();
            default -> List.of();
        };
        return error(code, servlet.getRequest().getRequestURI(), null, violations, headers);
    }

    private ResponseEntity<Object> error(
            ErrorCode code, String path, UUID submissionId, List<FieldViolation> violations, HttpHeaders originalHeaders
    ) {
        var message = switch (code) {
            case INVALID_REQUEST -> "Некорректная сдача, метаданные или имя файла";
            case NOT_FOUND -> "Сдача или запрошенный ресурс не найден";
            case METHOD_NOT_ALLOWED -> "HTTP-метод не поддерживается для этого ресурса";
            case NOT_ACCEPTABLE -> "Запрошенный формат ответа не поддерживается";
            case CONFLICT -> "Операция недоступна в текущем состоянии сдачи";
            case PAYLOAD_TOO_LARGE -> "Размер файла или запроса превышает допустимый лимит";
            case UNSUPPORTED_MEDIA_TYPE -> "Ожидается multipart/form-data с JSON-частью metadata и частью file";
            case UNSUPPORTED_FILE_TYPE -> "Поддерживаются только ZIP-архивы с расширением .zip";
            case DEPENDENCY_BAD_RESPONSE -> "Внутренний сервис вернул ответ, не соответствующий контракту";
            case DEPENDENCY_UNAVAILABLE -> "Store или Analyze недоступен; сдача могла быть обработана частично";
            case DEPENDENCY_TIMEOUT -> "Истекло время ожидания Store или Analyze; результат операции может быть неизвестен";
            case SERVICE_BUSY -> "Сервис анализа занят; попробуйте позже";
            default -> "Не удалось выполнить операцию из-за технической ошибки";
        };
        var headers = new HttpHeaders();
        headers.putAll(originalHeaders);
        if (code == ErrorCode.SERVICE_BUSY) {
            headers.set(HttpHeaders.RETRY_AFTER, "1");
        }
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new ResponseEntity<>(
                new ApiError(code, message, clock.instant(), path, submissionId, violations),
                headers, HttpStatusCode.valueOf(code.httpStatus())
        );
    }
}
