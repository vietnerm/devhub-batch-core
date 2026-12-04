package com.devhub.batch.api.dao;

import com.devhub.batch.api.dto.HealthDtos.TerminalRun;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import vn.io.devhub.flowsql.DataSet;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PR #11 review fix: HealthScoreDao.terminalRuns chạy trên H2 THẬT
 * (MODE=MySQL) — trước đây service test stub DAO nên window SQL (ROW_NUMBER
 * PARTITION BY TASK_ID) không được CI bảo vệ. Che phủ: cap RN <= 10, loại
 * RUNNING, thứ tự newest-first, DURATION_MS NULL, task lạ bị bỏ qua.
 */
class HealthScoreDaoH2Test {

    private static DataSet db;
    private static HealthScoreDao dao;

    @BeforeAll
    static void bootstrap() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:health-" + System.nanoTime()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        db = new DataSet(ds);
        runSchema();
        seed();
        dao = new HealthScoreDao(db);
    }

    /**
     * Chạy nguyên h2-schema.sql. Giống DatabaseMigrator.splitStatements: bỏ
     * comment line + dòng trống TRƯỚC khi split ';' — file có dấu ';' nằm
     * trong comment (vd "-- ... table for FK); ENTITY_ID ...") nên split trực
     * tiếp trên file thô sẽ gãy comment làm hai.
     */
    private static void runSchema() throws Exception {
        String body;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                HealthScoreDaoH2Test.class.getResourceAsStream("/sql/h2-schema.sql"), StandardCharsets.UTF_8))) {
            body = reader.lines()
                    .map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("--"))
                    .collect(Collectors.joining("\n"));
        }
        for (String statement : body.split(";")) {
            String s = statement.strip();
            if (!s.isEmpty()) db.execute(s);
        }
    }

    private static void seed() {
        db.execute("INSERT INTO SYS_SCHEDULED_TASKS (TASK_NAME, BEAN_CLASS) VALUES ('health-task-a', 'b')");
        // 13 terminal logs: i=2 SUCCESS, i=3 FAILED, i=4..11 SUCCESS (i=4 có
        // DURATION_MS NULL), i=12 TIMEOUT, i=0..1 SUCCESS cũ rơi khỏi window.
        for (int i = 0; i < 13; i++) {
            String status = i == 3 ? "FAILED" : i == 12 ? "TIMEOUT" : "SUCCESS";
            String duration = i == 4 ? "NULL" : String.valueOf(1000 + 100 * i);
            db.execute("INSERT INTO SYS_TASK_EXECUTION_LOGS "
                            + "(TASK_ID, STATUS, DURATION_MS, EXECUTED_AT) VALUES "
                            + "(1, '" + status + "', " + duration + ", '"
                            + LocalDateTime.of(2026, 12, 1, 8, 0).plusHours(i) + "')");
        }
        // RUNNING không terminal — phải bị loại khỏi mọi kết quả.
        db.execute("INSERT INTO SYS_TASK_EXECUTION_LOGS (TASK_ID, STATUS, DURATION_MS, EXECUTED_AT) "
                + "VALUES (1, 'RUNNING', 5000, '" + LocalDateTime.of(2026, 12, 2, 0, 0) + "')");
    }

    @Test
    void terminalRuns_capsAtTenNewestFirstAndExcludesRunning() {
        Map<Long, List<TerminalRun>> runs = dao.terminalRuns(List.of(1L));
        assertEquals(1, runs.size());
        List<TerminalRun> list = runs.get(1L);
        assertEquals(10, list.size(), "13 terminal logs → window cap 10");
        // Newest first: i=12 TIMEOUT, rồi SUCCESS (i=11 → 5), FAILED i=3 ở cuối.
        assertEquals("TIMEOUT", list.get(0).status());
        assertEquals("SUCCESS", list.get(1).status());
        assertEquals("FAILED", list.get(9).status());
        assertTrue(list.stream().noneMatch(r -> "RUNNING".equals(r.status())),
                "RUNNING không được vào window");
        // EXECUTED_AT giảm dần.
        for (int i = 1; i < list.size(); i++) {
            assertTrue(list.get(i - 1).executedAt().isAfter(list.get(i).executedAt()));
        }
        // DURATION_MS NULL của i=4 được map thành null (không crash).
        assertNull(list.get(8).durationMs(), "i=4 nằm trong window (thứ 9 mới→cũ) và có duration NULL");
        assertNotNull(list.get(0).executedAt());
    }

    @Test
    void terminalRuns_missingTaskAbsentAndEmptyInputSafe() {
        assertTrue(dao.terminalRuns(List.of()).isEmpty());
        Map<Long, List<TerminalRun>> runs = dao.terminalRuns(List.of(1L, 999L));
        assertEquals(1, runs.size(), "task 999 không tồn tại → absent");
        assertNotNull(runs.get(1L));
    }

    @Test
    void nullDurationMapsToNullNotZero() {
        // Riêng case NULL: dùng task phụ với 1 terminal log DURATION_MS NULL.
        db.execute("INSERT INTO SYS_SCHEDULED_TASKS (ID, TASK_NAME, BEAN_CLASS) "
                + "VALUES (2, 'health-task-null', 'b')");
        db.execute("INSERT INTO SYS_TASK_EXECUTION_LOGS (TASK_ID, STATUS, DURATION_MS, EXECUTED_AT) "
                + "VALUES (2, 'FAILED', NULL, '" + LocalDateTime.of(2026, 12, 1, 9, 0) + "')");
        Map<Long, List<TerminalRun>> runs = dao.terminalRuns(List.of(2L));
        List<TerminalRun> list = runs.get(2L);
        assertEquals(1, list.size());
        assertNull(list.get(0).durationMs());
        assertEquals("FAILED", list.get(0).status());
    }

    @Test
    void terminalRuns_equalTimestamps_stableOrderByIdDesc() {
        // Round 3 (manus): hai log cùng EXECUTED_AT phải có thứ tự ổn định —
        // outer ORDER BY thêm ID DESC khớp inner ROW_NUMBER (EXECUTED_AT DESC,
        // ID DESC), không phụ thuộc kế hoạch thực thi.
        db.execute("INSERT INTO SYS_SCHEDULED_TASKS (ID, TASK_NAME, BEAN_CLASS) "
                + "VALUES (3, 'health-task-tie', 'b')");
        LocalDateTime same = LocalDateTime.of(2026, 12, 3, 10, 0);
        db.execute("INSERT INTO SYS_TASK_EXECUTION_LOGS (TASK_ID, STATUS, DURATION_MS, EXECUTED_AT) "
                + "VALUES (3, 'FAILED', 1111, '" + same + "')");
        db.execute("INSERT INTO SYS_TASK_EXECUTION_LOGS (TASK_ID, STATUS, DURATION_MS, EXECUTED_AT) "
                + "VALUES (3, 'SUCCESS', 2222, '" + same + "')");
        List<TerminalRun> first = dao.terminalRuns(List.of(3L)).get(3L);
        List<TerminalRun> second = dao.terminalRuns(List.of(3L)).get(3L);
        assertEquals(2, first.size());
        assertEquals(first.get(0).durationMs(), second.get(0).durationMs(), "thứ tự ổn định giữa các lần gọi");
        assertEquals(2222L, first.get(0).durationMs(), "ID cao hơn (insert sau) đứng trước — khớp inner ROW_NUMBER");
        assertEquals(1111L, first.get(1).durationMs());
    }
}
