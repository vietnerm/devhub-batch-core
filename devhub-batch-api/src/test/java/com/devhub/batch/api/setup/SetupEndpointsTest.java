package com.devhub.batch.api.setup;

import com.devhub.batch.api.setup.DbProbe.Result;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bước 1 của setup: kiểm tra username/password và probe DB (H2 MySQL-mode). */
class SetupEndpointsTest {

    @Test
    void usernameRules() {
        assertTrue(isValidUsername("nguyenvan-a"));
        assertTrue(isValidUsername("ops.manager_01"));
        assertFalse(isValidUsername("a"));
        assertFalse(isValidUsername("có dấu"));
        assertFalse(isValidUsername("very-long-name-exceeding-32-characters-xxx"));
        assertFalse(isValidUsername(null));
    }

    @Test
    void passwordRules() {
        assertTrue(isValidPassword("mat-khau-manh-2026"));
        assertFalse(isValidPassword("short"));
        assertFalse(isValidPassword(null));
        assertFalse(isValidPassword("my-password-here"), "chứa 'password' phải bị từ chối");
    }

    @Test
    void dbProbe_rejectsUnknownScheme() {
        Result r = DbProbe.probe("jdbc:postgres://host/db", "u", "p");
        assertFalse(r.connectable());
        assertNotNull(r.guidance());
        assertNull(r.error());
    }

    @Test
    void dbProbe_blankUrl() {
        Result r = DbProbe.probe("", "u", "p");
        assertFalse(r.connectable());
    }

    @Test
    void dbProbe_h2InMemory_connectableAndCountsSchema() throws Exception {
        String url = "jdbc:h2:mem:probe-" + System.nanoTime()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1";
        // DB trống: connectable nhưng chưa có schema.
        Result empty = DbProbe.probe(url, "sa", "");
        assertTrue(empty.connectable(), () -> "error=" + empty.error());
        assertNotNull(empty.productName());
        assertTrue(empty.productName().contains("H2"), () -> empty.productName());
        assertFalse(empty.schemaPresent());
        assertNotNull(empty.guidance(), "phải gợi ý schema sẽ tự tạo khi app khởi động");

        // Dựng đúng schema hệ thống (như app sẽ làm) → schemaPresent + đếm task.
        try (var conn = java.sql.DriverManager.getConnection(url, "sa", "");
             var st = conn.createStatement()) {
            st.execute("CREATE TABLE SYS_SCHEDULED_TASKS (ID BIGINT PRIMARY KEY AUTO_INCREMENT, "
                    + "TASK_NAME VARCHAR(100) NOT NULL, STATUS VARCHAR(20) NOT NULL DEFAULT 'SCHEDULED')");
            st.execute("CREATE TABLE SYS_BATCH_MIGRATIONS (VERSION VARCHAR(64) NOT NULL)");
            st.execute("INSERT INTO SYS_SCHEDULED_TASKS (TASK_NAME) VALUES ('A'), ('B')");
        }
        Result ready = DbProbe.probe(url, "sa", "");
        assertTrue(ready.schemaPresent());
        assertEquals(2L, ready.taskCount());
        assertTrue(ready.migrationTablePresent());
        assertNull(ready.guidance());
    }

    @Test
    void dbProbe_connectionRefused_reportsGuidance() {
        Result r = DbProbe.probe("jdbc:mysql://127.0.0.1:1/nope", "u", "p");
        assertFalse(r.connectable());
        assertNotNull(r.guidance());
    }

    private static boolean isValidUsername(String username) {
        try {
            SetupController.validateUsername(username);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isValidPassword(String password) {
        try {
            SetupController.validateNewPassword(password);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
