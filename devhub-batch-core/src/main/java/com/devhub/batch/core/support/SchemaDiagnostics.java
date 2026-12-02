package com.devhub.batch.core.support;

import vn.io.devhub.flowsql.DataSet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Startup / on-demand schema verification: compares the columns that actually
 * exist in the running database against the columns the repository SQL expects.
 *
 * This is the answer to "requestManualRun failed with no visible cause":
 * when an old H2 file database or an un-migrated MySQL is missing the run
 * tracking columns, the failing UPDATE surfaces as a driver error while the
 * root cause lives in the schema. The check names the exact missing columns.
 *
 * Works on both H2 (INFORMATION_SCHEMA, identifiers lower-cased by
 * DATABASE_TO_LOWER=TRUE) and MySQL 8 (INFORMATION_SCHEMA, upper-cased) by
 * comparing case-insensitively in Java.
 */
public final class SchemaDiagnostics {

    private SchemaDiagnostics() {}

    /** Column expectations per table, mirroring V20260815+V20260816+V20260817 and sql/h2-schema.sql. */
    private static final Map<String, List<String>> REQUIRED_COLUMNS = buildRequired();

    private static Map<String, List<String>> buildRequired() {
        Map<String, List<String>> required = new LinkedHashMap<>();
        required.put("SYS_SCHEDULED_TASKS", List.of(
                "ID", "TASK_NAME", "BEAN_CLASS", "SCHEDULE_TYPE", "STATUS",
                "TIMEZONE", "MISFIRE_POLICY", "REQUEUE_ON_FAILURE", "TIMEOUT_SECONDS",
                "ATTEMPT_COUNT", "MAX_ATTEMPT",
                "PARAMETERS", "LAST_TRIGGER_ID", "LAST_TRIGGER_TYPE", "LAST_TRIGGER_AT",
                "LAST_TRIGGERED_BY", "LAST_TRIGGER_PARAMS", "PRE_RUN_STATUS",
                "WORKER_ID", "CLAIMED_AT", "LAST_RUN_AT", "NEXT_RUN_AT"));
        required.put("SYS_TASK_EXECUTION_LOGS", List.of(
                "ID", "TASK_ID", "WORKER_ID", "STATUS", "RESULT", "ERROR_MESSAGE",
                "EXECUTED_AT", "STARTED_AT", "FINISHED_AT", "DURATION_MS",
                "RUN_ID", "TRIGGER_TYPE", "PARAMETERS_SNAPSHOT"));
        return required;
    }

    /** Result of one verification run. */
    public record Report(boolean ok, Map<String, List<String>> missingColumns) {

        /** Flat "TABLE.column" list for logs and the diagnostics endpoint. */
        public List<String> flat() {
            List<String> flat = new ArrayList<>();
            missingColumns.forEach((table, cols) -> cols.forEach(c -> flat.add(table + "." + c)));
            return flat;
        }
    }

    /**
     * Reads INFORMATION_SCHEMA.COLUMNS and lists every required column that is
     * missing. Returns an empty report when the schema is complete. Never
     * throws for missing tables — those show up as "all columns missing".
     */
    public static Report verify(DataSet db) {
        List<Map<String, Object>> rows;
        try {
            rows = db.query("SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS "
                    + "WHERE TABLE_NAME IN ('SYS_SCHEDULED_TASKS','SYS_TASK_EXECUTION_LOGS')");
        } catch (RuntimeException e) {
            // Cannot even read INFORMATION_SCHEMA — report everything as unverified.
            Map<String, List<String>> allMissing = new LinkedHashMap<>();
            REQUIRED_COLUMNS.forEach((t, cols) -> allMissing.put(t, new ArrayList<>(cols)));
            return new Report(false, allMissing);
        }

        Map<String, List<String>> missing = new LinkedHashMap<>();
        REQUIRED_COLUMNS.forEach((table, cols) -> {
            List<String> absent = new ArrayList<>();
            for (String col : cols) {
                boolean found = rows.stream().anyMatch(r ->
                        table.equalsIgnoreCase(String.valueOf(r.getOrDefault("table_name", r.get("TABLE_NAME"))))
                        && col.equalsIgnoreCase(String.valueOf(r.getOrDefault("column_name", r.get("COLUMN_NAME")))));
                if (!found) absent.add(col);
            }
            if (!absent.isEmpty()) missing.put(table, absent);
        });
        return new Report(missing.isEmpty(), missing);
    }

    /** Startup log helper — one WARN line naming every missing column. */
    public static void logIfIncomplete(DataSet db, org.slf4j.Logger log) {
        Report report = verify(db);
        if (report.ok()) {
            log.info("event=schema.verified status=complete tables={}", REQUIRED_COLUMNS.size());
            return;
        }
        log.warn("event=schema.verified status=INCOMPLETE missing={}", String.join(",", report.flat()));
    }
}
