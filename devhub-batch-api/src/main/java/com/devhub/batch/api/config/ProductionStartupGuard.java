package com.devhub.batch.api.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * First-run / production safety gate — chạy TRƯỚC khi bean nào được tạo.
 *
 * Khi profile "production" đang bật, ứng dụng TỪ CHỐI KHỞI ĐỘNG nếu thiếu cấu
 * hình an toàn bắt buộc (fail-fast) và báo ĐÚNG TÊN biến còn thiếu:
 *
 *   - DB_URL / DB_USERNAME / BATCH_DB_PASSWORD  → datasource MySQL thật
 *   - BATCH_API_JWT_SECRET_HEX                  → secret HMAC riêng, >= 64 hex
 *   - mật khẩu admin (BATCH_API_ADMIN_PASSWORD hoặc BATCH_API_ADMIN_PASSWORD_HASH)
 *     hoặc mã bootstrap một lần BATCH_SETUP_TOKEN cho luồng First-run Setup
 *
 * Không bao giờ cho phép: H2, mật khẩu demo mặc định (admin123/viewer123),
 * secret hex mặc định trong file cấu hình, hoặc bật production cùng demo.
 *
 * Profile "mysql" (docker-compose local) KHÔNG bị chặn — chỉ được audit cảnh
 * báo ở {@link StartupSecurityAuditor} sau khi app lên, để stack demo compose
 * vẫn dựng được với giá trị mặc định.
 */
public class ProductionStartupGuard implements EnvironmentPostProcessor, Ordered {

    /** Giá trị mặc định của batch.api.jwt-secret-hex trong application.yml — bị cấm ở production. */
    static final String DEFAULT_JWT_HEX =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    static final String DEFAULT_ADMIN_PASSWORD = "admin123";
    static final String DEFAULT_VIEWER_PASSWORD = "viewer123";

    @Override
    public int getOrder() {
        // Sau ConfigDataEnvironmentPostProcessor (HIGHEST + 10) để đọc được yml.
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }

    /** Giá trị cấu hình liên quan an toàn, đọc một chỗ cho dễ kiểm thử. */
    public record Snapshot(
            List<String> activeProfiles,
            String dbUrl,
            String dbUsername,
            String dbPassword,
            String jwtSecretHex,
            String adminPassword,
            String adminPasswordHash,
            String viewerPassword,
            String setupToken,
            String corsOrigins) {
    }

    public record ValidationResult(List<String> fatal, List<String> warnings) {}

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication app) {
        Snapshot snapshot = readSnapshot(env);
        ValidationResult result = validate(snapshot);
        for (String warning : result.warnings()) {
            // Logging system chưa init ở giai đoạn EnvironmentPostProcessor — dùng stderr.
            System.err.println("[setup-guard] WARN: " + warning);
        }
        if (!result.fatal().isEmpty()) {
            String joined = String.join("\n  - ", result.fatal());
            throw new IllegalStateException(
                    "[First-run Setup guard] Profile \"" + String.join(",", snapshot.activeProfiles())
                            + "\" thiếu cấu hình an toàn bắt buộc — ứng dụng DỪNG KHỞI ĐỘNG "
                            + "(thiếu cấu hình an toàn thì dừng khởi động và báo đúng biến còn thiếu):\n  - " + joined
                            + "\nXem docs/DEPLOYMENT.md để cấu hình đầy đủ cho môi trường thật.");
        }
    }

    public static Snapshot readSnapshot(Environment env) {
        return new Snapshot(
                List.of(env.getActiveProfiles()),
                firstNonBlank(env.getProperty("DB_URL"), env.getProperty("flowsql.datasources.main.jdbc-url")),
                firstNonBlank(env.getProperty("DB_USERNAME"), env.getProperty("flowsql.datasources.main.username")),
                env.getProperty("BATCH_DB_PASSWORD"),
                env.getProperty("batch.api.jwt-secret-hex"),
                firstNonBlank(env.getProperty("BATCH_API_ADMIN_PASSWORD"), env.getProperty("batch.api.users[0].password")),
                env.getProperty("BATCH_API_ADMIN_PASSWORD_HASH"),
                firstNonBlank(env.getProperty("BATCH_API_VIEWER_PASSWORD"), env.getProperty("batch.api.users[1].password")),
                env.getProperty("BATCH_SETUP_TOKEN"),
                env.getProperty("batch.cors.allowed-origins"));
    }

    /** Kiểm thử được, không phụ thuộc Spring: rỗng fatal = đạt. */
    public static ValidationResult validate(Snapshot s) {
        List<String> fatal = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        boolean production = s.activeProfiles().contains("production");

        if (production && s.activeProfiles().contains("demo")) {
            fatal.add("Không được bật profile \"production\" cùng \"demo\" — demo seed dữ liệu mẫu và dùng H2, "
                    + "tuyệt đối không chạy trong môi trường thật.");
        }
        if (!production) {
            return new ValidationResult(fatal, warnings);
        }

        // --- Datasource: MySQL thật, không H2 --------------------------------
        if (isBlank(s.dbUrl())) {
            fatal.add("DB_URL chưa đặt — JDBC URL MySQL (ví dụ jdbc:mysql://host:3306/devhub_rbac).");
        } else if (s.dbUrl().toLowerCase(Locale.ROOT).startsWith("jdbc:h2:")) {
            fatal.add("DB_URL đang trỏ tới H2 — production không được tự dùng H2, cần MySQL qua profile production.");
        }
        if (isBlank(s.dbUsername())) {
            fatal.add("DB_USERNAME chưa đặt — user kết nối database.");
        }
        if (isBlank(s.dbPassword())) {
            fatal.add("BATCH_DB_PASSWORD chưa đặt — mật khẩu user database.");
        }

        // --- JWT secret: bắt buộc secret riêng, không dùng mặc định ----------
        if (isBlank(s.jwtSecretHex())) {
            fatal.add("BATCH_API_JWT_SECRET_HEX chưa đặt — secret HMAC cho access token (>= 64 ký tự hex = 32 bytes, "
                    + "sinh bằng: openssl rand -hex 32).");
        } else if (DEFAULT_JWT_HEX.equalsIgnoreCase(s.jwtSecretHex().trim())) {
            fatal.add("BATCH_API_JWT_SECRET_HEX đang dùng giá trị mặc định trong file cấu hình — bắt buộc đặt secret "
                    + "riêng qua biến môi trường (openssl rand -hex 32).");
        } else if (!s.jwtSecretHex().trim().matches("(?i)[0-9a-f]{64,}")) {
            fatal.add("BATCH_API_JWT_SECRET_HEX không hợp lệ — phải là hex, tối thiểu 64 ký tự (32 bytes), không Base64.");
        }

        // --- Tài khoản admin: env, hash, hoặc luồng First-run Setup ----------
        boolean hasAdminEnv = !isBlank(s.adminPassword()) || !isBlank(s.adminPasswordHash());
        boolean hasBootstrap = !isBlank(s.setupToken());
        if (!hasAdminEnv && !hasBootstrap) {
            fatal.add("Thiếu tài khoản admin: đặt BATCH_API_ADMIN_PASSWORD (hoặc BATCH_API_ADMIN_PASSWORD_HASH dạng "
                    + "BCrypt), hoặc đặt BATCH_SETUP_TOKEN để chạy luồng First-run Setup tạo admin đầu tiên tại "
                    + "POST /api/setup/bootstrap.");
        }
        if (!isBlank(s.adminPassword()) && DEFAULT_ADMIN_PASSWORD.equals(s.adminPassword())) {
            fatal.add("BATCH_API_ADMIN_PASSWORD đang là mật khẩu demo mặc định (admin123) — bắt buộc đổi.");
        }
        if (!isBlank(s.adminPasswordHash()) && !s.adminPasswordHash().trim().startsWith("$2")) {
            fatal.add("BATCH_API_ADMIN_PASSWORD_HASH phải là BCrypt hash (bắt đầu bằng $2a$/$2b$/$2y$).");
        }
        if (!isBlank(s.viewerPassword()) && DEFAULT_VIEWER_PASSWORD.equals(s.viewerPassword())) {
            fatal.add("BATCH_API_VIEWER_PASSWORD đang là mật khẩu demo mặc định (viewer123) — bắt buộc đổi hoặc bỏ "
                    + "tài khoản viewer ở production.");
        }

        // --- CORS: chỉ cảnh báo, không chặn ----------------------------------
        if (isBlank(s.corsOrigins()) || "*".equals(s.corsOrigins().trim())) {
            warnings.add("BATCH_API_CORS_ORIGINS chưa giới hạn (mặc định \"*\") — nên đặt đúng origin của web console.");
        }
        return new ValidationResult(fatal, warnings);
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    private static String firstNonBlank(String a, String b) {
        if (!isBlank(a)) return a;
        return b;
    }
}
