package com.devhub.batch.api.dao;

import com.devhub.batch.api.dto.WatchlistDtos.TaskWatch;
import com.devhub.batch.api.dto.WatchlistDtos.WatchlistItem;
import com.devhub.batch.api.dto.WatchlistDtos.WorkerWatch;
import com.devhub.batch.core.support.RowValues;
import org.springframework.stereotype.Repository;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.Rows;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static vn.io.devhub.flowsql.DataSet.params;

/**
 * Read/write model over SYS_USER_WATCHLIST (V20260818). Per-user pins of
 * tasks/workers backing the personalized dashboard widget and the in-app
 * anomaly alerts.
 *
 * ENTITY_ID is a VARCHAR for both entity kinds; task-id rows are validated
 * numeric by the service. Enrichment joins use dynamic named parameters
 * (:id0, :id1, ...) generated in Java — portable across H2 (demo) and
 * MySQL 8 (production) without dialect-specific casts.
 */
@Repository
public class WatchlistDao {

    /** Hard cap enforced by the service; kept here so query bounds match. */
    public static final int MAX_ITEMS_PER_USER = 50;

    private final DataSet db;

    public WatchlistDao(DataSet db) {
        this.db = db;
    }

    public List<WatchlistItem> listFor(String username) {
        List<WatchlistItem> items = new ArrayList<>();
        for (Map<String, Object> row : db.query(
                "SELECT ID, USERNAME, ENTITY_TYPE, ENTITY_ID, CREATED_AT FROM SYS_USER_WATCHLIST "
                        + "WHERE USERNAME = :username ORDER BY CREATED_AT DESC, ID DESC",
                params("username", username))) {
            items.add(fromRow(row));
        }
        return items;
    }

    public WatchlistItem findFor(String username, String entityType, String entityId) {
        List<Map<String, Object>> rows = db.query(
                "SELECT ID, USERNAME, ENTITY_TYPE, ENTITY_ID, CREATED_AT FROM SYS_USER_WATCHLIST "
                        + "WHERE USERNAME = :username AND ENTITY_TYPE = :entityType AND ENTITY_ID = :entityId",
                params("username", username, "entityType", entityType, "entityId", entityId));
        return rows.stream().findFirst().map(WatchlistDao::fromRow).orElse(null);
    }

    /** Inserts one pin and returns the persisted row (generated id + row CREATED_AT). */
    public WatchlistItem insert(String username, String entityType, String entityId) {
        Object key = db.insert(
                "INSERT INTO SYS_USER_WATCHLIST (USERNAME, ENTITY_TYPE, ENTITY_ID) "
                        + "VALUES (:username, :entityType, :entityId)",
                params("username", username, "entityType", entityType, "entityId", entityId));
        long id = key instanceof Number n ? n.longValue() : 0;
        // CREATED_AT comes from the DB default; read the row back for the truth.
        WatchlistItem persisted = findFor(username, entityType, entityId);
        return persisted != null ? persisted : new WatchlistItem(id, username, entityType, entityId, null);
    }

    /**
     * Returns 1 when a row was deleted, 0 when the pin was already gone.
     * Atomic single DELETE — affected-row count là nguồn sự thật (race-safe,
     * không còn cửa sổ findFor-then-DELETE report removed=1 dù 0 row).
     */
    public int delete(String username, String entityType, String entityId) {
        int removed = db.execute("DELETE FROM SYS_USER_WATCHLIST "
                        + "WHERE USERNAME = :username AND ENTITY_TYPE = :entityType AND ENTITY_ID = :entityId",
                params("username", username, "entityType", entityType, "entityId", entityId));
        return removed > 0 ? 1 : 0;
    }

    public int countFor(String username) {
        Object count = db.queryScalar(
                "SELECT COUNT(*) FROM SYS_USER_WATCHLIST WHERE USERNAME = :username",
                params("username", username));
        return count == null ? 0 : ((Number) count).intValue();
    }

    public boolean taskExists(long taskId) {
        Object found = db.queryScalar(
                "SELECT COUNT(*) FROM SYS_SCHEDULED_TASKS WHERE ID = :id", params("id", taskId));
        return found != null && ((Number) found).longValue() > 0;
    }

    public boolean workerExists(String workerId) {
        Object found = db.queryScalar(
                "SELECT COUNT(*) FROM SYS_SCHEDULER_WORKERS WHERE WORKER_ID = :id", params("id", workerId));
        return found != null && ((Number) found).longValue() > 0;
    }

    /* --- enrichment for GET /api/watchlist/detail --------------------------- */

    /**
     * Health snapshot per pinned task: status/next run + success rate over the
     * last 10 terminal runs (window function — supported by both H2 2.x in
     * MySQL mode and MySQL 8). Tasks already deleted are absent from the
     * result; the service turns the gap into missingTasks.
     */
    public List<TaskWatch> taskWatches(List<Long> taskIds) {
        if (taskIds.isEmpty()) return List.of();
        Map<String, Object> args = new HashMap<>();
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < taskIds.size(); i++) {
            if (i > 0) in.append(", ");
            in.append(":id").append(i);
            args.put("id" + i, taskIds.get(i));
        }
        String sql = """
                SELECT t.ID, t.TASK_NAME, t.STATUS, t.WORKER_ID, t.LAST_RUN_AT, t.NEXT_RUN_AT,
                       COUNT(r.RN) AS RUNS_WINDOW,
                       COALESCE(SUM(CASE WHEN r.STATUS = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS SUCCESS_WINDOW,
                       AVG(r.DURATION_MS) AS AVG_DURATION_MS
                FROM SYS_SCHEDULED_TASKS t
                LEFT JOIN (
                    SELECT TASK_ID, STATUS, DURATION_MS,
                           ROW_NUMBER() OVER (PARTITION BY TASK_ID ORDER BY EXECUTED_AT DESC, ID DESC) AS RN
                    FROM SYS_TASK_EXECUTION_LOGS
                    WHERE STATUS IN ('SUCCESS', 'FAILED', 'TIMEOUT')
                ) r ON r.TASK_ID = t.ID AND r.RN <= 10
                WHERE t.ID IN (%s)
                GROUP BY t.ID, t.TASK_NAME, t.STATUS, t.WORKER_ID, t.LAST_RUN_AT, t.NEXT_RUN_AT
                ORDER BY t.ID
                """.formatted(in);
        List<TaskWatch> out = new ArrayList<>();
        for (Map<String, Object> row : db.query(sql, args)) {
            long runs = Rows.getLong(row, "RUNS_WINDOW", 0);
            long success = Rows.getLong(row, "SUCCESS_WINDOW", 0);
            Object avg = Rows.get(row, "AVG_DURATION_MS");
            out.add(new TaskWatch(
                    Rows.getLong(row, "ID", 0),
                    Rows.str(row, "TASK_NAME"),
                    Rows.str(row, "STATUS"),
                    Rows.str(row, "WORKER_ID"),
                    RowValues.asLocalDateTime(Rows.get(row, "LAST_RUN_AT")),
                    RowValues.asLocalDateTime(Rows.get(row, "NEXT_RUN_AT")),
                    runs,
                    success,
                    runs > 0 ? Math.round(success * 1000.0 / runs) / 10.0 : 0.0,
                    avg == null ? null : Math.round(((Number) avg).doubleValue())));
        }
        return out;
    }

    /** Heartbeat snapshot per pinned worker; deregistered workerIds are absent. */
    public List<WorkerWatch> workerWatches(List<String> workerIds) {
        if (workerIds.isEmpty()) return List.of();
        Map<String, Object> args = new HashMap<>();
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < workerIds.size(); i++) {
            if (i > 0) in.append(", ");
            in.append(":wid").append(i);
            args.put("wid" + i, workerIds.get(i));
        }
        List<WorkerWatch> out = new ArrayList<>();
        for (Map<String, Object> row : db.query(
                "SELECT WORKER_ID, STATUS, MACHINE_NAME, LAST_HEARTBEAT_AT, CURRENT_TASK_ID, CURRENT_TASK_NAME "
                        + "FROM SYS_SCHEDULER_WORKERS WHERE WORKER_ID IN (" + in + ")",
                args)) {
            long currentTaskId = Rows.getLong(row, "CURRENT_TASK_ID", 0);
            out.add(new WorkerWatch(
                    Rows.str(row, "WORKER_ID"),
                    Rows.str(row, "STATUS"),
                    Rows.str(row, "MACHINE_NAME"),
                    RowValues.asLocalDateTime(Rows.get(row, "LAST_HEARTBEAT_AT")),
                    currentTaskId == 0 ? null : currentTaskId,
                    Rows.str(row, "CURRENT_TASK_NAME")));
        }
        return out;
    }

    private static WatchlistItem fromRow(Map<String, Object> row) {
        return new WatchlistItem(
                Rows.getLong(row, "ID", 0),
                Rows.str(row, "USERNAME"),
                Rows.str(row, "ENTITY_TYPE"),
                Rows.str(row, "ENTITY_ID"),
                RowValues.asLocalDateTime(Rows.get(row, "CREATED_AT")));
    }
}
