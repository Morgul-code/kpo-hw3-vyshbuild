package ru.hse.vyshbuild.store.controller;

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
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.error.FieldViolation;
import ru.hse.vyshbuild.store.service.ArtifactNotFoundException;
import ru.hse.vyshbuild.store.storage.FileStorageException;

@RestControllerAdvice
public class StoreExceptionHandler extends ResponseEntityExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(StoreExceptionHandler.class);

    private final Clock clock;

    public StoreExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(ArtifactNotFoundException.class)
    public ResponseEntity<Object> notFound(ArtifactNotFoundException exception, HttpServletRequest request) {
        return error(ErrorCode.NOT_FOUND, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(FileStorageException.class)
    public ResponseEntity<Object> storageFailure(FileStorageException exception, HttpServletRequest request) {
        var code = switch (exception.getReason()) {
            case NOT_FOUND -> ErrorCode.NOT_FOUND;
            case ALREADY_EXISTS -> ErrorCode.CONFLICT;
            case TOO_LARGE -> ErrorCode.PAYLOAD_TOO_LARGE;
            case IO_ERROR -> ErrorCode.INTERNAL_ERROR;
        };
        if (code == ErrorCode.INTERNAL_ERROR) {
            log.error("Artifact storage operation failed", exception);
        }
        return error(code, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler({IllegalArgumentException.class, MultipartException.class})
    public ResponseEntity<Object> invalidRequest(Exception exception, HttpServletRequest request) {
        return error(ErrorCode.INVALID_REQUEST, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpectedFailure(
            Exception exception, HttpServletRequest request, HttpServletResponse response
    ) {
        log.error("Unexpected artifact request failure", exception);
        if (response.isCommitted()) {
            // После начала передачи байтов нельзя заменить ответ JSON-ошибкой.
            return null;
        }
        response.reset();
        return error(ErrorCode.INTERNAL_ERROR, request.getRequestURI(), List.of(), HttpHeaders.EMPTY);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request
    ) {
        var servletRequest = (ServletWebRequest) request;
        if (servletRequest.getResponse() != null && servletRequest.getResponse().isCommitted()) {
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
                    .map(field -> new FieldViolation(field.getField(), field.getDefaultMessage()))
                    .toList();
            default -> List.of();
        };
        if (code == ErrorCode.INTERNAL_ERROR) {
            log.error("HTTP request processing failed", exception);
        }
        return error(code, servletRequest.getRequest().getRequestURI(), violations, headers);
    }

    private ResponseEntity<Object> error(
            ErrorCode code, String path, List<FieldViolation> violations, HttpHeaders originalHeaders
    ) {
        var message = switch (code) {
            case INVALID_REQUEST -> "Некорректный запрос или метаданные файла";
            case NOT_FOUND -> "Артефакт или запрошенный ресурс не найден";
            case METHOD_NOT_ALLOWED -> "HTTP-метод не поддерживается для этого ресурса";
            case NOT_ACCEPTABLE -> "Запрошенный формат ответа не поддерживается";
            case CONFLICT -> "Артефакт с таким идентификатором уже существует";
            case PAYLOAD_TOO_LARGE -> "Размер файла или запроса превышает допустимый лимит";
            case UNSUPPORTED_MEDIA_TYPE -> "Неподдерживаемый Content-Type запроса";
            default -> "Не удалось выполнить операцию с артефактом";
        };
        var headers = new HttpHeaders();
        headers.putAll(originalHeaders);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var body = new ApiError(code, message, clock.instant(), path, null, violations);
        return new ResponseEntity<>(body, headers, HttpStatusCode.valueOf(code.httpStatus()));
    }
}
