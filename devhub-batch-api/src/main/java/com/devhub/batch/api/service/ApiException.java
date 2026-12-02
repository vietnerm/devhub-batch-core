package com.devhub.batch.api.service;

/** HTTP-aware business exception mapped by GlobalExceptionHandler. */
public class ApiException extends RuntimeException {

    private final int status;
    /** Stable machine-readable classification (e.g. DB_SCHEMA_MISMATCH) for the UI. */
    private final String code;

    public ApiException(int status, String message) {
        this(status, message, null);
    }

    public ApiException(int status, String message, String code) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int getStatus() { return status; }

    /** Null when the failure needs no special UI handling. */
    public String getCode() { return code; }

    public static ApiException notFound(String message) { return new ApiException(404, message); }
    public static ApiException conflict(String message) { return new ApiException(409, message); }
    public static ApiException badRequest(String message) { return new ApiException(400, message); }

    public static ApiException conflict(String message, String code) {
        return new ApiException(409, message, code);
    }
}
