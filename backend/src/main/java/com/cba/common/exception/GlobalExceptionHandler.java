package com.cba.common.exception;

import com.cba.common.response.ApiResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(CbaException.class)
    public ResponseEntity<ApiResponse<Void>> handleCbaException(CbaException ex) {
        log.warn("CBA domain exception [{}]: {}", ex.getErrorCode(), ex.getMessage());
        if (!ex.getDetails().isEmpty()) {
            List<ApiResponse.ApiError> errors = new java.util.ArrayList<>();
            errors.add(new ApiResponse.ApiError(ex.getErrorCode(), ex.getMessage(), null));
            ex.getDetails().forEach(d -> errors.add(new ApiResponse.ApiError(d.code(), d.message(), d.field())));
            return ResponseEntity.status(ex.getHttpStatus()).body(ApiResponse.errors(errors));
        }
        return ResponseEntity
            .status(ex.getHttpStatus())
            .body(ApiResponse.error(ex.getErrorCode(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        List<ApiResponse.ApiError> errors = ex.getBindingResult()
            .getFieldErrors()
            .stream()
            .map(fe -> new ApiResponse.ApiError(
                "VALIDATION_ERROR",
                fe.getDefaultMessage(),
                fe.getField()
            ))
            .toList();
        return ResponseEntity.badRequest().body(ApiResponse.errors(errors));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        List<ApiResponse.ApiError> errors = ex.getConstraintViolations()
            .stream()
            .map(cv -> new ApiResponse.ApiError(
                "VALIDATION_ERROR",
                cv.getMessage(),
                cv.getPropertyPath().toString()
            ))
            .toList();
        return ResponseEntity.badRequest().body(ApiResponse.errors(errors));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity
            .status(HttpStatus.FORBIDDEN)
            .body(ApiResponse.error("ACCESS_DENIED", "You do not have permission to perform this action"));
    }

    /** A wrong HTTP method is the caller's mistake: 405 with Allow, not a 500 from the catch-all below. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        var response = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        var supported = ex.getSupportedHttpMethods();
        if (supported != null) {
            response.allow(supported.toArray(org.springframework.http.HttpMethod[]::new));
        }
        return response.body(ApiResponse.error("METHOD_NOT_ALLOWED", ex.getMessage()));
    }

    /**
     * A query or path value of the wrong type (e.g. {@code ?status=FOO} for an enum) is the
     * caller's mistake: 400 naming the parameter, and the allowed values for an enum — not a 500
     * from the catch-all below. The rejected value is not echoed back.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        Class<?> type = ex.getRequiredType();
        String message = "Invalid value for parameter '" + ex.getName() + "'";
        if (type != null && type.isEnum()) {
            message += "; allowed: " + Arrays.stream(type.getEnumConstants())
                .map(Object::toString).collect(Collectors.joining(", "));
        }
        return ResponseEntity.badRequest().body(ApiResponse.errors(List.of(
            new ApiResponse.ApiError("INVALID_PARAMETER", message, ex.getName()))));
    }

    /**
     * Two requests changed the same row at once and this one lost on {@code @Version} (e.g. two
     * administrators approving the same maker-checker entry). It was a 500 until cont. 101.
     */
    @ExceptionHandler(org.springframework.dao.OptimisticLockingFailureException.class)
    public ResponseEntity<ApiResponse<Void>> handleOptimisticLock(org.springframework.dao.OptimisticLockingFailureException ex) {
        log.warn("Concurrent update refused: {}", ex.getMessage());
        return ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT)
            .body(ApiResponse.error("CONCURRENT_UPDATE", "This record was changed by someone else at the same time; reload and try again"));
    }

    /**
     * A request body that isn't readable JSON, or a field of the wrong type (an unknown enum value,
     * text for a number). Until cont. 102 this fell through to the generic handler: a 500 on every
     * endpoint. The value itself isn't echoed (it may be personal data); the field is named.
     */
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(
            org.springframework.http.converter.HttpMessageNotReadableException ex) {
        if (ex.getCause() instanceof com.fasterxml.jackson.databind.exc.MismatchedInputException mie
                && !mie.getPath().isEmpty()) {
            String field = mie.getPath().stream()
                .map(r -> r.getFieldName() != null ? r.getFieldName() : "[" + r.getIndex() + "]")
                .collect(Collectors.joining(".")).replace(".[", "[");
            Class<?> type = mie.getTargetType();
            String message = "Invalid value for field '" + field + "'";
            if (type != null && type.isEnum()) {
                message += "; allowed: " + Arrays.stream(type.getEnumConstants())
                    .map(Object::toString).collect(Collectors.joining(", "));
            }
            return ResponseEntity.badRequest().body(ApiResponse.errors(List.of(
                new ApiResponse.ApiError("INVALID_FIELD", message, field))));
        }
        return ResponseEntity.badRequest()
            .body(ApiResponse.error("MALFORMED_REQUEST", "The request body is not valid JSON"));
    }

    /** A required query parameter left out: 400 naming it (until cont. 102 a 500). */
    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParameter(
            org.springframework.web.bind.MissingServletRequestParameterException ex) {
        return ResponseEntity.badRequest().body(ApiResponse.errors(List.of(new ApiResponse.ApiError(
            "MISSING_PARAMETER", "Required parameter '" + ex.getParameterName() + "' is missing",
            ex.getParameterName()))));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneric(Exception ex) {
        // Spring MVC's own client errors (unknown path 404, unsupported content type 415, missing
        // header or part 400, …) carry their status. Answer with it instead of a 500; the code is the
        // status name and the message the standard phrase, so nothing from the request is echoed.
        if (ex instanceof org.springframework.web.ErrorResponse er && er.getStatusCode().is4xxClientError()) {
            HttpStatus status = HttpStatus.resolve(er.getStatusCode().value());
            String code = status != null ? status.name() : "CLIENT_ERROR";
            String message = status != null ? status.getReasonPhrase() : "Client error";
            log.warn("Client error [{}]: {}", code, ex.getClass().getSimpleName());
            return ResponseEntity.status(er.getStatusCode()).body(ApiResponse.error(code, message));
        }
        log.error("Unhandled exception", ex);
        return ResponseEntity
            .internalServerError()
            .body(ApiResponse.error("INTERNAL_ERROR", "An unexpected error occurred"));
    }
}
