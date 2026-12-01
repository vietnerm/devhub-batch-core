package com.devhub.batch.api.dao;

import com.devhub.batch.api.dao.map.MonitorRowMapper;
import com.devhub.batch.api.dto.MonitorDtos.LogDto;
import org.springframework.stereotype.Repository;
import vn.io.devhub.flowsql.DataSet;

import java.util.List;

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
                   l.EXECUTED_AT, l.STARTED_AT, l.FINISHED_AT, l.DURATION_MS, t.TASK_NAME
            FROM SYS_TASK_EXECUTION_LOGS l
            LEFT JOIN SYS_SCHEDULED_TASKS t ON t.ID = l.TASK_ID
            """;

    public List<LogDto> findByTask(Long taskId, int limit) {
        return monitorMapper.logFromRows(db.query(
                SELECT + " WHERE l.TASK_ID = :taskId ORDER BY l.EXECUTED_AT DESC, l.ID DESC LIMIT :lim",
                params("taskId", taskId, "lim", limit)));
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
