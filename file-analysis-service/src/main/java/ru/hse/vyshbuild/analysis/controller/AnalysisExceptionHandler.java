package ru.hse.vyshbuild.analysis.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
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
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import ru.hse.vyshbuild.analysis.client.ArtifactStoreException;
import ru.hse.vyshbuild.analysis.service.AnalysisBusyException;
import ru.hse.vyshbuild.analysis.service.AnalysisConflictException;
import ru.hse.vyshbuild.analysis.service.BuildReportNotFoundException;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.error.FieldViolation;

@RestControllerAdvice
public class AnalysisExceptionHandler extends ResponseEntityExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(AnalysisExceptionHandler.class);
    private final Clock clock;

    public AnalysisExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(ArtifactStoreException.class)
    public ResponseEntity<Object> storeFailure(ArtifactStoreException exception, HttpServletRequest request) {
        var code = switch (exception.getReason()) {
            case NOT_FOUND -> ErrorCode.NOT_FOUND;
            case UNAVAILABLE -> ErrorCode.DEPENDENCY_UNAVAILABLE;
            case TIMEOUT -> ErrorCode.DEPENDENCY_TIMEOUT;
            case BAD_RESPONSE -> ErrorCode.DEPENDENCY_BAD_RESPONSE;
        };
        log.warn("Store dependency request failed: {}", exception.getReason(), exception);
        return error(code, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(BuildReportNotFoundException.class)
    public ResponseEntity<Object> notFound(BuildReportNotFoundException exception, HttpServletRequest request) {
        return error(ErrorCode.NOT_FOUND, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(AnalysisConflictException.class)
    public ResponseEntity<Object> conflict(AnalysisConflictException exception, HttpServletRequest request) {
        return error(ErrorCode.CONFLICT, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(AnalysisBusyException.class)
    public ResponseEntity<Object> busy(AnalysisBusyException exception, HttpServletRequest request) {
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, "1");
        return error(ErrorCode.SERVICE_BUSY, request.getRequestURI(), List.of(), headers);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Object> invalidRequest(IllegalArgumentException exception, HttpServletRequest request) {
        return error(ErrorCode.INVALID_REQUEST, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpectedFailure(
            Exception exception, HttpServletRequest request, HttpServletResponse response
    ) {
        log.error("Unexpected analysis request failure", exception);
        if (response.isCommitted()) {
            return null;
        }
        response.reset();
        return error(ErrorCode.INTERNAL_ERROR, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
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
            case MethodArgumentNotValidException invalid -> invalid.getBindingResult().getFieldErrors().stream()
                    .map(field -> new FieldViolation(field.getField(), field.getDefaultMessage())).toList();
            case MethodArgumentTypeMismatchException mismatch ->
                    List.of(new FieldViolation(mismatch.getName(), "Некорректное значение параметра"));
            default -> List.of();
        };
        return error(code, servlet.getRequest().getRequestURI(), violations, headers);
    }

    private ResponseEntity<Object> error(
            ErrorCode code, String path, List<FieldViolation> violations, HttpHeaders originalHeaders
    ) {
        var message = switch (code) {
            case INVALID_REQUEST -> "Некорректный запрос анализа или метаданные";
            case NOT_FOUND -> "Артефакт в Store или запрошенный отчёт не найден";
            case METHOD_NOT_ALLOWED -> "HTTP-метод не поддерживается для этого ресурса";
            case NOT_ACCEPTABLE -> "Запрошенный формат ответа не поддерживается";
            case CONFLICT -> "Для этой сдачи уже сохранён отчёт с другим артефактом или метаданными";
            case PAYLOAD_TOO_LARGE -> "Запрос превышает допустимый размер";
            case UNSUPPORTED_MEDIA_TYPE -> "Ожидается Content-Type application/json";
            case DEPENDENCY_BAD_RESPONSE -> "Store вернул ответ, не соответствующий контракту";
            case DEPENDENCY_UNAVAILABLE -> "Store недоступен или передача артефакта прервана";
            case DEPENDENCY_TIMEOUT -> "Истекло время ожидания ответа или данных от Store";
            case SERVICE_BUSY -> "Сервис анализа занят; повторите запрос позже";
            default -> "Не удалось выполнить анализ из-за технической ошибки";
        };
        var headers = new HttpHeaders();
        headers.putAll(originalHeaders);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new ResponseEntity<>(
                new ApiError(code, message, clock.instant(), path, null, violations),
                headers, HttpStatusCode.valueOf(code.httpStatus())
        );
    }
}
