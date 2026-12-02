package com.devhub.batch.api.service;

import com.devhub.batch.api.security.AuthService.BadCredentialsException;
import com.devhub.batch.core.repository.JdbcTaskRepository.RepositoryException;
import com.devhub.batch.core.support.SqlDiagnostics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.Instant;
import java.util.Map;

/**
 * Consistent JSON error shape: {status, code, message, timestamp}.
 *
 * {@code code} is a stable machine-readable classification the UI switches on
 * (TASK_STATE_CONFLICT, DB_SCHEMA_MISMATCH, DB_ERROR, VALIDATION, ...); the
 * long explanation stays in the message. Database details (SQLState, vendor
 * code, root cause) are logged server-side only — never returned to clients.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> apiException(ApiException e) {
        return error(e.getStatus(), e.getMessage(), e.getCode());
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<Map<String, Object>> badCredentials(BadCredentialsException e) {
        return error(401, e.getMessage(), "AUTH");
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> accessDenied(AccessDeniedException e) {
        return error(403, "Yêu cầu vai trò ADMIN (ADMIN role required)", "FORBIDDEN");
    }

    @ExceptionHandler({IllegalArgumentException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class,
            HandlerMethodValidationException.class,
            HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<Map<String, Object>> badRequest(Exception e) {
        return error(400, e.getMessage() == null ? "Invalid request" : e.getMessage(), "VALIDATION");
    }

    @ExceptionHandler(RepositoryException.class)
    public ResponseEntity<Map<String, Object>> repository(RepositoryException e) {
        String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        if (message.contains("unique") || message.contains("duplicate") || message.contains("uk_task_name")) {
            return error(409, "TASK_NAME đã tồn tại (task name must be unique)", "UNIQUE_VIOLATION");
        }
        // Full cause chain (SQLState, vendor code, root message) is logged here
        // with taskId/runId context — the client only gets the classification.
        log.error("event=api.repository_error", e);
        SqlDiagnostics.Diagnostic d = SqlDiagnostics.describe(e);
        return error(500, SqlDiagnostics.guidance(d.code()), d.code());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception e) {
        log.error("event=api.unexpected_error", e);
        return error(500, "Internal error: " + e.getMessage(), "INTERNAL");
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String message, String code) {
        Map<String, Object> body = Map.of(
                "status", status,
                "code", code == null ? "INTERNAL" : code,
                "message", message == null ? "" : message,
                "timestamp", Instant.now().toString());
        return ResponseEntity.status(status).body(body);
    }
}
