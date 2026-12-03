package com.devhub.batch.api.dao;

import com.devhub.batch.api.dao.map.MonitorRowMapper;
import com.devhub.batch.api.dto.MonitorDtos.FailureTop;
import com.devhub.batch.core.support.RowValues;
import org.springframework.stereotype.Repository;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.Rows;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static vn.io.devhub.flowsql.DataSet.params;

/** Aggregations for the dashboard KPI + timeline. MySQL 8 (production): bucket
 *  giờ tính trong SQL (F-09); H2 (demo): giữ đường phân nhóm Java. */
@Repository
public class StatsDao {

    private final DataSet db;
    private final MonitorRowMapper monitorMapper;

    public StatsDao(DataSet db, MonitorRowMapper monitorMapper) {
        this.db = db;
        this.monitorMapper = monitorMapper;
    }

    public Map<String, Long> workersByStatus() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : db.query(
                "SELECT STATUS, COUNT(*) AS C FROM SYS_SCHEDULER_WORKERS GROUP BY STATUS")) {
            counts.put(Rows.str(row, "STATUS"), Rows.getLong(row, "C", 0));
        }
        return counts;
    }

    public Map<String, Long> executionsByStatus(LocalDateTime since) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : db.query(
                "SELECT STATUS, COUNT(*) AS C FROM SYS_TASK_EXECUTION_LOGS WHERE EXECUTED_AT >= :since GROUP BY STATUS",
                params("since", since))) {
            counts.put(Rows.str(row, "STATUS"), Rows.getLong(row, "C", 0));
        }
        return counts;
    }

    public long avgDurationSince(LocalDateTime since) {
        Object avg = db.queryScalar(
                "SELECT COALESCE(AVG(DURATION_MS), 0) FROM SYS_TASK_EXECUTION_LOGS WHERE EXECUTED_AT >= :since",
                params("since", since));
        return avg == null ? 0 : Math.round(((Number) avg).doubleValue());
    }

    /** (executedAt, status) rows since the cutoff for the hourly timeline. */
    public List<Object[]> executionRowsSince(LocalDateTime since) {
        List<Object[]> out = new ArrayList<>();
        for (Map<String, Object> row : db.query(
                "SELECT EXECUTED_AT, STATUS FROM SYS_TASK_EXECUTION_LOGS WHERE EXECUTED_AT >= :since",
                params("since", since))) {
            out.add(new Object[]{RowValues.asLocalDateTime(Rows.get(row, "EXECUTED_AT")), Rows.str(row, "STATUS")});
        }
        return out;
    }

    /** F-09: MySQL prod tính bucket giờ trong SQL — trả về {BUCKET, STATUS, C}. */
    public boolean supportsSqlHourBuckets() {
        return db.dbType() == vn.io.devhub.flowsql.DBType.MYSQL;
    }

    public List<Map<String, Object>> executionHourBucketsSince(LocalDateTime since) {
        return db.query(
                "SELECT DATE_FORMAT(EXECUTED_AT, '%Y-%m-%d %H:00') AS BUCKET, STATUS, COUNT(*) AS C "
                + "FROM SYS_TASK_EXECUTION_LOGS WHERE EXECUTED_AT >= :since "
                + "GROUP BY DATE_FORMAT(EXECUTED_AT, '%Y-%m-%d %H:00'), STATUS",
                params("since", since));
    }

    public List<FailureTop> topFailures(LocalDateTime since, int limit) {
        return monitorMapper.failureFromRows(db.query("""
                SELECT t.TASK_NAME AS TASK_NAME, COUNT(*) AS C
                FROM SYS_TASK_EXECUTION_LOGS l
                JOIN SYS_SCHEDULED_TASKS t ON t.ID = l.TASK_ID
                WHERE l.STATUS IN ('FAILED','TIMEOUT') AND l.EXECUTED_AT >= :since
                GROUP BY t.TASK_NAME ORDER BY C DESC LIMIT :lim
                """, params("since", since, "lim", limit)));
    }
}
