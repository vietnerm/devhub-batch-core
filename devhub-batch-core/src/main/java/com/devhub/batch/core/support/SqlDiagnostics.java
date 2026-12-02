package com.devhub.batch.core.support;

import java.sql.SQLException;

/**
 * Extracts the diagnostic triple (SQLState, vendor error code, root message)
 * from a driver exception chain and classifies it for operator-facing errors.
 *
 * The raw SQLException never reaches the client — the API layer logs the full
 * chain server-side (with taskId/runId, never parameter values) and returns
 * only the classification code plus actionable guidance.
 */
public final class SqlDiagnostics {

    private SqlDiagnostics() {}

    /** Classification codes returned to the UI alongside the HTTP status. */
    public static final String CODE_SCHEMA_MISMATCH = "DB_SCHEMA_MISMATCH";
    public static final String CODE_DB_ERROR = "DB_ERROR";

    /** Immutable diagnostic snapshot for one failed database operation. */
    public record Diagnostic(String code, String sqlState, Integer errorCode, String rootMessage) {

        public boolean schemaMismatch() {
            return CODE_SCHEMA_MISMATCH.equals(code);
        }
    }

    /**
     * Walks the cause chain looking for the deepest {@link SQLException} and
     * derives the classification. Non-SQL causes classify as {@code DB_ERROR}
     * with null sqlState/errorCode (message preserved for the log).
     */
    public static Diagnostic describe(Throwable failure) {
        Throwable root = failure;
        SQLException sql = null;
        Throwable deepest = failure;
        while (root != null) {
            if (root instanceof SQLException s) sql = s;
            if (root.getCause() == null) deepest = root;
            root = root.getCause();
        }
        String sqlState = sql == null ? null : sql.getSQLState();
        Integer errorCode = sql == null ? null : sql.getErrorCode();
        String message = deepest.getMessage() == null ? String.valueOf(deepest) : deepest.getMessage();
        boolean mismatch = isSchemaMismatch(sqlState, message);
        return new Diagnostic(mismatch ? CODE_SCHEMA_MISMATCH : CODE_DB_ERROR, sqlState, errorCode, message);
    }

    /** True for "missing column/table" class errors on H2 (MODE=MySQL) and MySQL 8. */
    public static boolean isSchemaMismatch(String sqlState, String message) {
        if (sqlState != null) {
            String s = sqlState.toUpperCase();
            // 42S21/42S22: duplicate/unknown column, 42S02: table unknown,
            // 42703: undefined column (SQL standard flavour).
            if ("42S21".equals(s) || "42S22".equals(s) || "42S02".equals(s) || "42703".equals(s)) {
                return true;
            }
        }
        if (message == null) return false;
        String m = message.toLowerCase();
        return m.contains("column not found")
                || m.contains("unknown column")
                || m.contains("table not found")
                || m.contains("was not found")
                || m.contains("doesn't exist");
    }

    /** Server log line fragment — operation context without any parameter values. */
    public static String logFragment(String operation, Long taskId, String runId, Diagnostic d) {
        return "event=repo." + operation + "_failed"
                + " taskId=" + taskId
                + " runId=" + runId
                + " code=" + d.code()
                + " sqlState=" + d.sqlState()
                + " errorCode=" + d.errorCode()
                + " error=" + d.rootMessage();
    }

    /** Short Vietnamese guidance for the classification — safe to show in the UI. */
    public static String guidance(String code) {
        if (CODE_SCHEMA_MISMATCH.equals(code)) {
            return "Schema cơ sở dữ liệu thiếu cột/bảng mà mã nguồn mong đợi. "
                    + "Chạy lại migration (MySQL: khởi động lại API với migrate-on-startup=true; "
                    + "H2 demo: khởi động lại để áp dụng sql/h2-schema.sql hoặc xóa file ./data/batch-demo "
                    + "để khởi tạo lại) rồi thử lại. Chi tiết cột lỗi nằm trong log server.";
        }
        return "Lỗi cơ sở dữ liệu khi ghi nhận yêu cầu. Kiểm tra log server "
                + "(mã SQLState/errorCode được ghi kèm taskId và runId) rồi thử lại.";
    }
}
