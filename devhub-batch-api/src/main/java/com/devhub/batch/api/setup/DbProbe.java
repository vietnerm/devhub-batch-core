package com.devhub.batch.api.setup;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Properties;

/**
 * Bước 1 của luồng First-run Setup: kiểm tra kết nối database + schema trước
 * khi lưu cấu hình. Chỉ đọc (SELECT COUNT), tuyệt đối không ghi/xóa gì —
 * an toàn để chạy trên database đã có dữ liệu.
 *
 * Chỉ chấp nhận driver có sẵn trên classpath (jdbc:mysql: / jdbc:h2:) — mọi
 * scheme khác bị từ chối với thông báo rõ ràng. Mật khẩu KHÔNG BAO GIỜ xuất
 * hiện trong kết quả trả về.
 */
public final class DbProbe {

    private DbProbe() {}

    public record Result(
            boolean connectable,
            String productName,
            String productVersion,
            boolean schemaPresent,
            Long taskCount,
            boolean migrationTablePresent,
            /** Gợi ý hành động cho người triển khai; null khi OK. */
            String guidance,
            /** Thông báo lỗi kỹ thuật (đã cắt gọn) — chỉ trả khi connectable=false. */
            String error) {

        public static Result failure(String guidance, String error) {
            return new Result(false, null, null, false, null, false, guidance, error);
        }
    }

    public static Result probe(String jdbcUrl, String username, String password) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return Result.failure("Thiếu JDBC URL (jdbc:mysql://host:3306/database).", null);
        }
        String lower = jdbcUrl.trim().toLowerCase(Locale.ROOT);
        if (!lower.startsWith("jdbc:mysql:") && !lower.startsWith("jdbc:h2:")) {
            return Result.failure("Chỉ hỗ trợ jdbc:mysql: (MySQL 8) hoặc jdbc:h2: (demo/thử nội bộ). "
                    + "Driver khác chưa có trên classpath.", null);
        }
        DriverManager.setLoginTimeout(8);
        Properties props = new Properties();
        if (username != null && !username.isBlank()) props.setProperty("user", username);
        if (password != null && !password.isBlank()) props.setProperty("password", password);
        props.setProperty("connectTimeout", "8000");
        props.setProperty("socketTimeout", "8000");

        try (Connection conn = DriverManager.getConnection(jdbcUrl.trim(), props)) {
            var meta = conn.getMetaData();
            String product = meta.getDatabaseProductName();
            String version = meta.getDatabaseProductVersion();
            String productName = product == null ? "unknown" : product;
            String productVersion = version == null ? "unknown" : version.split("\n")[0].trim();

            long taskCount = -1;
            boolean schemaPresent;
            try (Statement st = conn.createStatement()) {
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM SYS_SCHEDULED_TASKS")) {
                    rs.next();
                    taskCount = rs.getLong(1);
                    schemaPresent = true;
                } catch (SQLException schemaMissing) {
                    schemaPresent = false;
                }
                boolean migrations = false;
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM SYS_BATCH_MIGRATIONS")) {
                    rs.next();
                    migrations = true;
                } catch (SQLException ignore) {
                    // Bảng migration chưa có — DatabaseMigrator sẽ tự tạo khi migrate-on-startup.
                }
                String guidance = schemaPresent
                        ? null
                        : "Kết nối OK nhưng chưa có bảng SYS_SCHEDULED_TASKS — schema sẽ được tạo tự động khi app "
                                + "khởi động (H2: sql/h2-schema.sql; MySQL: DatabaseMigrator).";
                return new Result(true, productName, productVersion, schemaPresent, taskCount, migrations,
                        guidance, null);
            }
        } catch (SQLException e) {
            String message = e.getMessage();
            if (message != null && message.length() > 300) message = message.substring(0, 300);
            String guidance = message != null && message.toLowerCase(Locale.ROOT).contains("access denied")
                    ? "Sai username/mật khẩu database."
                    : "Không kết nối được database — kiểm tra host/port, firewall và trạng thái MySQL.";
            return Result.failure(guidance, message);
        }
    }
}
