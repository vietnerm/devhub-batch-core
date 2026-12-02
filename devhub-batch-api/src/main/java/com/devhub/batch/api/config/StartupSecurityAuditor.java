package com.devhub.batch.api.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Audit an toàn khi khởi động cho các profile KHÔNG phải demo (mysql, custom...).
 *
 * Khác với {@link ProductionStartupGuard} (chặn startup của profile production),
 * auditor này chỉ GHI LOG WARN các cấu hình còn không an toàn — compose local
 * với mật khẩu mặc định vẫn dựng được để demo, nhưng log nói rõ biến nào cần
 * đổi trước khi đưa ra môi trường thật.
 */
@Component
@Order(0)
public class StartupSecurityAuditor implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupSecurityAuditor.class);

    private final Environment env;

    public StartupSecurityAuditor(Environment env) {
        this.env = env;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<String> active = List.of(env.getActiveProfiles());
        if (active.contains("demo")) {
            return; // demo profile dùng giá trị mặc định là chủ ý thiết kế.
        }
        List<String> warnings = new ArrayList<>();
        String jwt = env.getProperty("batch.api.jwt-secret-hex");
        if (jwt == null || ProductionStartupGuard.DEFAULT_JWT_HEX.equalsIgnoreCase(jwt.trim())) {
            warnings.add("BATCH_API_JWT_SECRET_HEX đang là giá trị mặc định — đặt secret riêng (openssl rand -hex 32).");
        }
        String adminPassword = firstNonBlank(
                env.getProperty("BATCH_API_ADMIN_PASSWORD"), env.getProperty("batch.api.users[0].password"));
        if (adminPassword == null || adminPassword.isBlank()
                || ProductionStartupGuard.DEFAULT_ADMIN_PASSWORD.equals(adminPassword)) {
            warnings.add("BATCH_API_ADMIN_PASSWORD chưa đặt hoặc còn mật khẩu demo mặc định (admin123).");
        }
        String viewerPassword = firstNonBlank(
                env.getProperty("BATCH_API_VIEWER_PASSWORD"), env.getProperty("batch.api.users[1].password"));
        if (viewerPassword != null && ProductionStartupGuard.DEFAULT_VIEWER_PASSWORD.equals(viewerPassword)) {
            warnings.add("BATCH_API_VIEWER_PASSWORD đang là mật khẩu demo mặc định (viewer123).");
        }
        String cors = env.getProperty("batch.cors.allowed-origins");
        if (cors == null || cors.isBlank() || "*".equals(cors.trim())) {
            warnings.add("BATCH_API_CORS_ORIGINS chưa giới hạn — nên đặt đúng origin của web console.");
        }
        for (String w : warnings) {
            log.warn("event=security.audit warning=\"{}\"", w);
        }
        if (!warnings.isEmpty()) {
            log.warn("event=security.audit_summary unsafe_configs={} profile={}", warnings.size(), active);
        } else {
            log.info("event=security.audit_summary unsafe_configs=0 profile={}", active);
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b;
    }
}
