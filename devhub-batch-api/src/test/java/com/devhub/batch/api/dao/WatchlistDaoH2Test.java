package com.devhub.batch.api.dao;

import com.devhub.batch.api.dto.WatchlistDtos.TaskWatch;
import com.devhub.batch.api.dto.WatchlistDtos.WatchlistItem;
import com.devhub.batch.api.dto.WatchlistDtos.WorkerWatch;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.h2.jdbcx.JdbcDataSource;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.FlowSqlException;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PR #10 review fix: WatchlistDao chạy trên H2 THẬT (MODE=MySQL) — window
 * SQL của taskWatches trước đây không có test nào chạm tới (service test
 * stub DAO) nên không được bảo vệ. Test này che phủ: window function, cap
 * RN <= 10, loại RUNNING, success-rate math, enrich worker, và contract
 * race của insert (UNIQUE → FlowSqlException SQLState 23505) + delete
 * atomic theo rowcount.
 */
class WatchlistDaoH2Test {

    private static DataSet db;
    private static WatchlistDao dao;

    @BeforeAll
    static void bootstrap() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:watchlist-" + System.nanoTime()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        db = new DataSet(ds);
        runSchema();
        seed();
        dao = new WatchlistDao(db);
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
                WatchlistDaoH2Test.class.getResourceAsStream("/sql/h2-schema.sql"), StandardCharsets.UTF_8))) {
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
        db.execute("INSERT INTO SYS_SCHEDULED_TASKS (TASK_NAME, BEAN_CLASS) VALUES ('watch-task-a', 'b')");
        db.execute("INSERT INTO SYS_SCHEDULED_TASKS (TASK_NAME, BEAN_CLASS) VALUES ('watch-task-b', 'b')");
        db.execute("INSERT INTO SYS_SCHEDULER_WORKERS (WORKER_ID, STATUS) VALUES ('w-alpha', 'ONLINE')");
        db.execute("INSERT INTO SYS_SCHEDULER_WORKERS (WORKER_ID, STATUS, CURRENT_TASK_ID, CURRENT_TASK_NAME) "
                + "VALUES ('w-beta', 'RUNNING', 1, 'watch-task-a')");

        // Task 1: 13 terminal logs (5 FAILED cũ nhất + 8 SUCCESS mới nhất) →
        // window 10 lần cuối = 2 FAILED + 8 SUCCESS → rate 80.0.
        // i=0..4 FAILED; i=5..12 SUCCESS; EXECUTED_AT tăng dần theo i.
        for (int i = 0; i < 13; i++) {
            String status = i < 5 ? "FAILED" : "SUCCESS";
            db.execute("INSERT INTO SYS_TASK_EXECUTION_LOGS "
                            + "(TASK_ID, STATUS, DURATION_MS, EXECUTED_AT) VALUES "
                            + "(1, '" + status + "', " + (1000 + 100 * i) + ", '"
                            + LocalDateTime.of(2026, 12, 1, 8, 0).plusHours(i) + "')");
        }
        // Task 1: thêm RUNNING — phải bị loại khỏi window (không terminal).
        db.execute("INSERT INTO SYS_TASK_EXECUTION_LOGS (TASK_ID, STATUS, EXECUTED_AT) "
                + "VALUES (1, 'RUNNING', '" + LocalDateTime.of(2026, 12, 2, 0, 0) + "')");
        // Task 2: chỉ RUNNING → window rỗng; 1 log DURATION_MS NULL.
        db.execute("INSERT INTO SYS_TASK_EXECUTION_LOGS (TASK_ID, STATUS, DURATION_MS, EXECUTED_AT) "
                + "VALUES (2, 'RUNNING', NULL, '" + LocalDateTime.of(2026, 12, 2, 1, 0) + "')");
    }

    @Test
    void taskWatches_windowCapAndSuccessRateOnRealH2() {
        List<TaskWatch> rows = dao.taskWatches(List.of(1L));
        assertEquals(1, rows.size());
        TaskWatch a = rows.get(0);
        assertEquals(1L, a.id());
        assertEquals(10, a.runsWindow(), "window phải cap 10 (13 terminal logs)");
        assertEquals(8, a.successWindow(), "8 SUCCESS trong window (2 FAILED đầu bị rơi ra)");
        assertEquals(80.0, a.successRatePct(), 0.0001);
        assertNotNull(a.avgDurationMs());
    }

    @Test
    void taskWatches_runningOnlyTaskHasEmptyWindow() {
        List<TaskWatch> rows = dao.taskWatches(List.of(2L));
        assertEquals(1, rows.size());
        assertEquals(0, rows.get(0).runsWindow());
        assertEquals(0.0, rows.get(0).successRatePct());
        assertNull(rows.get(0).avgDurationMs());
    }

    @Test
    void taskWatches_missingTaskAbsent() {
        List<TaskWatch> rows = dao.taskWatches(List.of(1L, 2L, 999L));
        assertEquals(2, rows.size(), "task 999 không tồn tại → không có row");
        assertEquals(1L, rows.get(0).id());
        assertEquals(2L, rows.get(1).id());
    }

    @Test
    void workerWatches_snapshotAndMissingWorkerAbsent() {
        List<WorkerWatch> rows = dao.workerWatches(List.of("w-alpha", "w-beta", "w-ghost"));
        assertEquals(2, rows.size());
        WorkerWatch alpha = rows.stream().filter(w -> "w-alpha".equals(w.workerId())).findFirst().orElseThrow();
        assertEquals("ONLINE", alpha.status());
        assertNull(alpha.currentTaskId());
        WorkerWatch beta = rows.stream().filter(w -> "w-beta".equals(w.workerId())).findFirst().orElseThrow();
        assertEquals("RUNNING", beta.status());
        assertEquals(1L, beta.currentTaskId());
        assertEquals("watch-task-a", beta.currentTaskName());
    }

    @Test
    void insertFindDeleteCountRoundtrip_deleteAtomicByRowcount() {
        dao.insert("u1", "TASK", "1");
        WatchlistItem found = dao.findFor("u1", "TASK", "1");
        assertNotNull(found);
        assertNotNull(found.createdAt(), "CREATED_AT từ DB default phải được đọc lại");
        assertEquals(1, dao.countFor("u1"));

        assertEquals(1, dao.delete("u1", "TASK", "1"), "xóa row tồn tại → 1");
        assertEquals(0, dao.delete("u1", "TASK", "1"), "xóa lần nữa → 0 (rowcount, không phải findFor stale)");
        assertEquals(0, dao.countFor("u1"));
    }

    @Test
    void duplicateInsertSurfacesAs23505_duplicateKeyContract() {
        dao.insert("u2", "WORKER", "w-alpha");
        // Contract mà WatchlistService.add dựa vào để trả về row có sẵn khi
        // 2 request song song pin cùng entity (PR #10 review fix).
        FlowSqlException ex = assertThrows(FlowSqlException.class,
                () -> dao.insert("u2", "WORKER", "w-alpha"));
        SQLException cause = (SQLException) ex.getCause();
        while (cause != null && cause.getCause() instanceof SQLException deeper) cause = deeper;
        assertNotNull(cause, "phải có SQLException trong cause-chain");
        boolean duplicate = "23505".equals(cause.getSQLState())
                || cause.getMessage().toLowerCase().contains("duplicate")
                || cause.getMessage().toLowerCase().contains("unique");
        assertTrue(duplicate, "SQLState/message phải nhận diện được duplicate key: " + cause.getMessage());
        assertNotEquals(0, dao.countFor("u2"));
    }
}
