package com.omkar.accounts.exception;

import com.omkar.accounts.dto.ErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApiException(ApiException ex) {
        // Avoid logging raw identifiers/emails/tokens (PII redaction rule from design doc).
        log.warn("Request failed with code={} status={} retryable={}", ex.getCode(), ex.getStatus().value(), ex.isRetryable());
        String statusLabel = ex.getStatus() == HttpStatus.SERVICE_UNAVAILABLE ? "UNKNOWN" : ex.getCode();
        ErrorResponse body = new ErrorResponse(statusLabel, ex.getCode(), ex.getMessage(), ex.isRetryable());
        return ResponseEntity.status(ex.getStatus()).body(body);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        if (message.isBlank()) {
            message = "Request validation failed.";
        }
        ErrorResponse body = new ErrorResponse("INVALID_INPUT", "INVALID_INPUT", message, false);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ErrorResponse> handleMissingHeader(MissingRequestHeaderException ex) {
        String headerName = ex.getHeaderName();
        if ("Authorization".equalsIgnoreCase(headerName)) {
            ErrorResponse body = new ErrorResponse(
                    "UNAUTHORIZED_SIGNUP_SESSION",
                    "UNAUTHORIZED_SIGNUP_SESSION",
                    "Missing Authorization header with verified signup session token.",
                    false
            );
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(body);
        }
        ErrorResponse body = new ErrorResponse(
                "INVALID_INPUT",
                "MISSING_HEADER",
                "Missing required header: " + headerName,
                false
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException ex) {
        ErrorResponse body = new ErrorResponse("INVALID_INPUT", "INVALID_JSON", "Malformed or missing JSON request body.", false);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
        log.error("Unexpected server error type={}", ex.getClass().getSimpleName());
        ErrorResponse body = new ErrorResponse(
                "UNKNOWN",
                "UNKNOWN_OR_UNAVAILABLE",
                "Temporary failure; retry safely using the same Idempotency-Key for registrations.",
                true
        );
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }
}
