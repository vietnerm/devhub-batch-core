package com.devhub.batch.api.config;

import com.devhub.batch.api.config.ProductionStartupGuard.Snapshot;
import com.devhub.batch.api.config.ProductionStartupGuard.ValidationResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * First-run Setup guard: profile "production" thiếu cấu hình an toàn bắt buộc
 * phải fail-fast và báo ĐÚNG TÊN biến còn thiếu; các profile khác không bị chặn.
 */
class ProductionStartupGuardTest {

    private static Snapshot production(String dbUrl, String user, String password, String jwt,
                                       String adminPassword, String adminHash, String setupToken) {
        return new Snapshot(List.of("production"), dbUrl, user, password, jwt,
                adminPassword, adminHash, null, setupToken, "*");
    }

    @Test
    void productionWithEverythingConfigured_passes() {
        Snapshot s = production("jdbc:mysql://db:3306/devhub_rbac", "batch", "pw", "a".repeat(64),
                "correct-horse-battery", null, null);
        ValidationResult r = ProductionStartupGuard.validate(s);
        assertEquals(0, r.fatal().size(), () -> "unexpected fatal: " + r.fatal());
        assertTrue(r.warnings().size() >= 1, "CORS * phải là cảnh báo, không phải fatal");
    }

    @Test
    void productionMissingDatabaseConfig_namesExactVariables() {
        Snapshot s = production("", "", "", "a".repeat(64), "pw-12345678", null, null);
        List<String> fatal = ProductionStartupGuard.validate(s).fatal();
        assertTrue(containsEntry(fatal, "DB_URL"));
        assertTrue(containsEntry(fatal, "DB_USERNAME"));
        assertTrue(containsEntry(fatal, "BATCH_DB_PASSWORD"));
    }

    @Test
    void productionWithH2Url_rejected() {
        Snapshot s = production("jdbc:h2:file:./data/batch-demo", "sa", "x", "a".repeat(64),
                "pw-12345678", null, null);
        List<String> fatal = ProductionStartupGuard.validate(s).fatal();
        assertTrue(containsEntry(fatal, "H2"));
    }

    @Test
    void productionWithDefaultJwtSecret_rejected() {
        Snapshot s = production("jdbc:mysql://db:3306/devhub_rbac", "u", "p",
                ProductionStartupGuard.DEFAULT_JWT_HEX, "pw-12345678", null, null);
        List<String> fatal = ProductionStartupGuard.validate(s).fatal();
        assertTrue(containsEntry(fatal, "BATCH_API_JWT_SECRET_HEX"));
    }

    @Test
    void productionWithShortJwtSecret_rejected() {
        Snapshot s = production("jdbc:mysql://db:3306/devhub_rbac", "u", "p", "abcd1234",
                "pw-12345678", null, null);
        List<String> fatal = ProductionStartupGuard.validate(s).fatal();
        assertTrue(containsEntry(fatal, "hex"));
    }

    @Test
    void productionWithNoAdminCredentialAndNoSetupToken_namesAllOptions() {
        Snapshot s = production("jdbc:mysql://db:3306/devhub_rbac", "u", "p", "a".repeat(64),
                null, null, null);
        List<String> fatal = ProductionStartupGuard.validate(s).fatal();
        assertTrue(containsEntry(fatal, "BATCH_API_ADMIN_PASSWORD"));
        assertTrue(containsEntry(fatal, "BATCH_SETUP_TOKEN"));
    }

    @Test
    void productionWithDefaultAdminPassword_rejected() {
        Snapshot s = production("jdbc:mysql://db:3306/devhub_rbac", "u", "p", "a".repeat(64),
                "admin123", null, null);
        List<String> fatal = ProductionStartupGuard.validate(s).fatal();
        assertTrue(containsEntry(fatal, "mật khẩu demo mặc định"));
    }

    @Test
    void productionWithBootstrapTokenOnly_passes() {
        Snapshot s = production("jdbc:mysql://db:3306/devhub_rbac", "u", "p", "a".repeat(64),
                null, null, "one-time-setup-code-very-long");
        ValidationResult r = ProductionStartupGuard.validate(s);
        assertEquals(0, r.fatal().size(), () -> "bootstrap path phải được chấp nhận: " + r.fatal());
    }

    @Test
    void productionWithAdminHashOnly_passes() {
        Snapshot s = production("jdbc:mysql://db:3306/devhub_rbac", "u", "p", "a".repeat(64),
                null, "$2a$10$abcdefghijklmnopqrstuv", null);
        ValidationResult r = ProductionStartupGuard.validate(s);
        assertEquals(0, r.fatal().size(), () -> "hash path phải được chấp nhận: " + r.fatal());
    }

    @Test
    void productionPlusDemoProfiles_rejected() {
        Snapshot s = new Snapshot(List.of("production", "demo"), "jdbc:mysql://db:3306/devhub", "u", "p",
                "a".repeat(64), "pw-12345678", null, null, null, "*");
        List<String> fatal = ProductionStartupGuard.validate(s).fatal();
        assertTrue(containsEntry(fatal, "demo"));
    }

    @Test
    void nonProductionProfile_neverFatal() {
        Snapshot mysql = new Snapshot(List.of("mysql"), "", "", ProductionStartupGuard.DEFAULT_JWT_HEX,
                "admin123", null, "viewer123", null, null, "*");
        ValidationResult r = ProductionStartupGuard.validate(mysql);
        assertEquals(0, r.fatal().size(), "mysql/compose profile không bị guard chặn");
        Snapshot demo = new Snapshot(List.of("demo"), "", "", ProductionStartupGuard.DEFAULT_JWT_HEX,
                "admin123", null, null, null, null, "*");
        assertEquals(0, ProductionStartupGuard.validate(demo).fatal().size());
    }

    private static boolean containsEntry(List<String> messages, String needle) {
        return messages.stream().anyMatch(m -> m.contains(needle));
    }
}
