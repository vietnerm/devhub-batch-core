package com.devhub.batch.api.dao;

import com.devhub.batch.api.dto.HealthDtos.TerminalRun;
import com.devhub.batch.core.support.RowValues;
import org.springframework.stereotype.Repository;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.Rows;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Read model for the task health score: the last 10 terminal runs per task
 * (window function — portable across H2 2.x MODE=MySQL and MySQL 8).
 */
@Repository
public class HealthScoreDao {

    private static final int RUNS_WINDOW = 10;

    private final DataSet db;

    public HealthScoreDao(DataSet db) {
        this.db = db;
    }

    /** Terminal runs (newest first) per requested task id; missing tasks are absent. */
    public Map<Long, List<TerminalRun>> terminalRuns(List<Long> taskIds) {
        Map<Long, List<TerminalRun>> out = new HashMap<>();
        if (taskIds == null || taskIds.isEmpty()) return out;

        Map<String, Object> args = new HashMap<>();
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < taskIds.size(); i++) {
            if (i > 0) in.append(", ");
            in.append(":id").append(i);
            args.put("id" + i, taskIds.get(i));
        }

        String sql = """
                SELECT TASK_ID, STATUS, DURATION_MS, EXECUTED_AT, ID
                FROM (
                    SELECT TASK_ID, STATUS, DURATION_MS, EXECUTED_AT, ID,
                           ROW_NUMBER() OVER (
                               PARTITION BY TASK_ID ORDER BY EXECUTED_AT DESC, ID DESC) AS RN
                    FROM SYS_TASK_EXECUTION_LOGS
                    WHERE STATUS IN ('SUCCESS', 'FAILED', 'TIMEOUT')
                      AND TASK_ID IN (%s)
                ) ranked
                WHERE RN <= %d
                ORDER BY TASK_ID, EXECUTED_AT DESC, ID DESC
                """.formatted(in, RUNS_WINDOW);

        for (Map<String, Object> row : db.query(sql, args)) {
            long taskId = Rows.getLong(row, "TASK_ID", 0);
            Object duration = Rows.get(row, "DURATION_MS");
            out.computeIfAbsent(taskId, k -> new ArrayList<>()).add(new TerminalRun(
                    Rows.str(row, "STATUS"),
                    duration == null ? null : ((Number) duration).longValue(),
                    RowValues.asLocalDateTime(Rows.get(row, "EXECUTED_AT"))));
        }
        return out;
    }
}
