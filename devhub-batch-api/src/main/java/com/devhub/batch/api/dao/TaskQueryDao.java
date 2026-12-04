package com.devhub.batch.api.dao;

import com.devhub.batch.api.dao.map.TaskRowMapper;
import com.devhub.batch.api.dto.HealthDtos.ScoreLevel;
import com.devhub.batch.api.dto.HealthDtos.TerminalRun;
import com.devhub.batch.api.dto.TaskDtos.TaskDto;
import com.devhub.batch.api.dto.TaskDtos.TaskPage;
import com.devhub.batch.api.service.HealthScoreService;
import org.springframework.stereotype.Repository;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.Rows;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Read model over SYS_SCHEDULED_TASKS — pagination/search/stats the scheduler
 * itself never needs. Strictly read-only; every write still goes through the
 * core TaskRepository so invariants (NEXT_RUN_AT single source of truth, Y5)
 * are preserved.
 */
@Repository
public class TaskQueryDao {

    private static final Set<String> SORTABLE = Set.of("ID", "TASK_NAME", "STATUS", "NEXT_RUN_AT", "LAST_RUN_AT", "PRIORITY");

    private final DataSet db;
    private final TaskRowMapper taskMapper;
    private final HealthScoreService healthScoreService;
    private final HealthScoreDao healthScoreDao;

    public TaskQueryDao(DataSet db, TaskRowMapper taskMapper,
                        HealthScoreService healthScoreService, HealthScoreDao healthScoreDao) {
        this.db = db;
        this.taskMapper = taskMapper;
        this.healthScoreService = healthScoreService;
        this.healthScoreDao = healthScoreDao;
    }

    public TaskPage page(String status, String q, int page, int size, String sort, String dir) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        Map<String, Object> args = new HashMap<>();
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            where.append(" AND STATUS = :status");
            args.put("status", status.trim().toUpperCase());
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (TASK_NAME LIKE :q0 OR BEAN_CLASS LIKE :q1"
                    + " OR COALESCE(FUNCTION_CODE,'') LIKE :q2 OR COALESCE(DESCRIPTION,'') LIKE :q3)");
            args.put("q0", like);
            args.put("q1", like);
            args.put("q2", like);
            args.put("q3", like);
        }

        String column = sort != null ? sort.trim().toUpperCase() : "ID";
        if (!SORTABLE.contains(column)) column = "ID";
        String direction = "desc".equalsIgnoreCase(dir) ? "DESC" : "ASC";

        long total = ((Number) db.queryScalar(
                "SELECT COUNT(*) FROM SYS_SCHEDULED_TASKS" + where, args)).longValue();

        String sql = "SELECT * FROM SYS_SCHEDULED_TASKS" + where
                + " ORDER BY " + column + " " + direction + ", ID DESC"
                + " LIMIT :lim OFFSET :off";
        args.put("lim", size);
        args.put("off", (long) Math.max(0, page - 1) * size);

        List<TaskDto> items = taskMapper.fromRows(db.query(sql, args));
        items = stampHealth(items);
        return new TaskPage(items, total, page, size);
    }

    /**
     * Health stamp cho từng row (score + level) — một window query cho cả
     * page thay vì per-task; null score khi task chưa từng chạy terminal.
     */
    private List<TaskDto> stampHealth(List<TaskDto> items) {
        if (items.isEmpty()) return items;
        List<Long> ids = items.stream().map(TaskDto::id).collect(Collectors.toList());
        Map<Long, List<TerminalRun>> runsByTask = healthScoreDao.terminalRuns(ids);
        return items.stream().map(item -> {
            ScoreLevel score = healthScoreService.quickScore(
                    item.status(), runsByTask.getOrDefault(item.id(), List.of()));
            return item.withHealth(score.score(), score.level());
        }).collect(Collectors.toList());
    }

    public Map<String, Long> countByStatus() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : db.query(
                "SELECT STATUS, COUNT(*) AS C FROM SYS_SCHEDULED_TASKS GROUP BY STATUS")) {
            counts.put(Rows.str(row, "STATUS"), Rows.getLong(row, "C", 0));
        }
        return counts;
    }

    /** Job catalog: every task grouped under its BEAN_CLASS (usage + orphan detection). */
    public List<Map<String, Object>> allWithBeanClass() {
        return db.query(
                "SELECT ID, TASK_NAME, STATUS, BEAN_CLASS FROM SYS_SCHEDULED_TASKS ORDER BY ID",
                DataSet.params());
    }
}
