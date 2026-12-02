package com.devhub.batch.api.dao;

import com.devhub.batch.api.dao.map.MonitorRowMapper;
import com.devhub.batch.api.dto.MonitorDtos.LogDto;
import com.devhub.batch.api.dto.MonitorDtos.LogPage;
import org.springframework.stereotype.Repository;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.Rows;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static vn.io.devhub.flowsql.DataSet.params;

/** Read model over SYS_TASK_EXECUTION_LOGS (execution history + realtime tail). */
@Repository
public class LogQueryDao {

    private final DataSet db;
    private final MonitorRowMapper monitorMapper;

    public LogQueryDao(DataSet db, MonitorRowMapper monitorMapper) {
        this.db = db;
        this.monitorMapper = monitorMapper;
    }

    private static final String SELECT = """
            SELECT l.ID, l.TASK_ID, l.WORKER_ID, l.STATUS, l.RESULT, l.ERROR_MESSAGE,
                   l.EXECUTED_AT, l.STARTED_AT, l.FINISHED_AT, l.DURATION_MS,
                   l.RUN_ID, l.TRIGGER_TYPE, l.PARAMETERS_SNAPSHOT, t.TASK_NAME
            FROM SYS_TASK_EXECUTION_LOGS l
            LEFT JOIN SYS_SCHEDULED_TASKS t ON t.ID = l.TASK_ID
            """;

    private static final Set<String> LOG_STATUSES = Set.of("SUCCESS", "FAILED", "TIMEOUT");

    public List<LogDto> findByTask(Long taskId, int limit) {
        return monitorMapper.logFromRows(db.query(
                SELECT + " WHERE l.TASK_ID = :taskId ORDER BY l.EXECUTED_AT DESC, l.ID DESC LIMIT :lim",
                params("taskId", taskId, "lim", limit)));
    }

    public LogDto findById(long id) {
        return monitorMapper.logFromRows(db.query(
                SELECT + " WHERE l.ID = :id",
                params("id", id))).stream().findFirst().orElse(null);
    }

    /** First log row for a run correlation id (newest first). */
    public LogDto findByRunId(Long taskId, String runId) {
        return monitorMapper.logFromRows(db.query(
                SELECT + " WHERE l.TASK_ID = :taskId AND l.RUN_ID = :runId "
                        + "ORDER BY l.EXECUTED_AT DESC, l.ID DESC LIMIT 1",
                params("taskId", taskId, "runId", runId))).stream().findFirst().orElse(null);
    }

    /**
     * Paged execution history for the inspector: filter by status
     * (SUCCESS/FAILED/TIMEOUT), time window on EXECUTED_AT, or the runId of a
     * specific "Chạy ngay" request.
     */
    public LogPage page(Long taskId, String status, LocalDateTime fromUtc, LocalDateTime toUtc,
                        String runId, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE l.TASK_ID = :taskId");
        List<String> conditions = new ArrayList<>();
        if (status != null && LOG_STATUSES.contains(status.toUpperCase())) {
            conditions.add("l.STATUS = :status");
        }
        if (fromUtc != null) conditions.add("l.EXECUTED_AT >= :fromTs");
        if (toUtc != null) conditions.add("l.EXECUTED_AT <= :toTs");
        if (runId != null && !runId.isBlank()) conditions.add("l.RUN_ID = :runId");
        for (String condition : conditions) where.append(" AND ").append(condition);

        String order = " ORDER BY l.EXECUTED_AT DESC, l.ID DESC LIMIT :lim OFFSET :off";
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, size));

        Map<String, Object> p = new HashMap<>(params(
                "taskId", taskId, "lim", safeSize, "off", (safePage - 1) * safeSize));
        if (status != null && LOG_STATUSES.contains(status.toUpperCase())) p.put("status", status.toUpperCase());
        if (fromUtc != null) p.put("fromTs", fromUtc);
        if (toUtc != null) p.put("toTs", toUtc);
        if (runId != null && !runId.isBlank()) p.put("runId", runId.trim());

        List<LogDto> items = monitorMapper.logFromRows(db.query(SELECT + where + order, p));

        // Count query has no LIMIT/OFFSET placeholders — strip them so the
        // binder never sees unused named parameters.
        Map<String, Object> cp = new HashMap<>(p);
        cp.remove("lim");
        cp.remove("off");
        String countSql = "SELECT COUNT(*) FROM SYS_TASK_EXECUTION_LOGS l" + where;
        Object total = db.queryScalar(countSql, cp);
        long totalValue = total instanceof Number n ? n.longValue() : 0;
        return new LogPage(items, totalValue, safePage, safeSize);
    }

    /** Realtime tail: log rows created after the given id, oldest first. */
    public List<LogDto> tailAfter(long afterId, int limit) {
        return monitorMapper.logFromRows(db.query(
                SELECT + " WHERE l.ID > :afterId ORDER BY l.ID ASC LIMIT :lim",
                params("afterId", afterId, "lim", limit)));
    }

    public long maxId() {
        Object value = db.queryScalar("SELECT COALESCE(MAX(ID), 0) FROM SYS_TASK_EXECUTION_LOGS", params());
        return value == null ? 0 : ((Number) value).longValue();
    }

    public List<LogDto> recentFailures(int limit) {
        return monitorMapper.logFromRows(db.query(
                SELECT + " WHERE l.STATUS IN ('FAILED','TIMEOUT') ORDER BY l.EXECUTED_AT DESC LIMIT :lim",
                params("lim", limit)));
    }
}
