package com.devhub.batch.api.controller;

import com.devhub.batch.core.support.SchemaDiagnostics;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.DBType;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Diagnostics cho vai trò ADMIN và DBA:
 *
 *  - GET /api/diagnostics/schema — so sánh cột thực tế của DB đang chạy với
 *    cột mà repository SQL mong đợi, gọi đúng tên cột thiếu thay vì 500 chung.
 *  - GET /api/diagnostics/dbinfo — metadata DB + connection pool (Hikari),
 *    phục vụ trang "DBA" của Ops Console. Chỉ đọc, không truy vấn bảng nghiệp vụ.
 *
 * DBA là vai trò đọc-diagnostics: KHÔNG có quyền ghi task (các endpoint ghi
 * vẫn yêu cầu ADMIN riêng).
 */
@RestController
@RequestMapping("/api/diagnostics")
public class DiagnosticsController {

    /** Che giá trị password/encrypt key trong JDBC URL khi trả về client. */
    private static final Pattern URL_SECRET = Pattern.compile("(?i)(password|pwd|encrypt_key)=([^&;]*)");

    private final DataSet db;

    public DiagnosticsController(DataSet db) {
        this.db = db;
    }

    @GetMapping("/schema")
    @PreAuthorize("hasRole('ADMIN') or hasRole('DBA')")
    public Map<String, Object> schema() {
        SchemaDiagnostics.Report report = SchemaDiagnostics.verify(db);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dbType", db.dbType() == null ? "unknown" : db.dbType().name());
        body.put("schemaOk", report.ok());
        body.put("missingColumns", report.flat());
        body.put("guidance", report.ok()
                ? "Schema khớp với mã nguồn."
                : "Database thiếu cột liệt kê ở missingColumns — chạy migration (MySQL) hoặc khởi động lại "
                  + "API để áp dụng sql/h2-schema.sql (H2 demo); với file H2 cũ có thể xóa ./data/batch-demo để khởi tạo lại.");
        return body;
    }

    /** Metadata DB + pool cho trang DBA. Không trả về credential (URL được che). */
    @GetMapping("/dbinfo")
    @PreAuthorize("hasRole('ADMIN') or hasRole('DBA')")
    public Map<String, Object> dbInfo() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dbType", db.dbType() == null ? "unknown" : db.dbType().name());
        try (Connection conn = db.getDataSource().getConnection()) {
            DatabaseMetaData md = conn.getMetaData();
            body.put("productName", md.getDatabaseProductName());
            body.put("productVersion", md.getDatabaseProductVersion());
            body.put("driverName", md.getDriverName());
            body.put("driverVersion", md.getDriverVersion());
            body.put("connectionUser", md.getUserName());
            body.put("jdbcUrl", sanitizeUrl(md.getURL()));
        } catch (Exception e) {
            // Không ném 500 cho cả trang DBA — nhánh lỗi hiển thị ngay trên panel.
            body.put("metadataError", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        appendPoolInfo(body);
        return body;
    }

    private static String sanitizeUrl(String url) {
        return url == null ? null : URL_SECRET.matcher(url).replaceAll("$1***");
    }

    /** Thống kê Hikari pool (flowsql dùng HikariCP) — bỏ qua khi pool chưa khởi động. */
    private void appendPoolInfo(Map<String, Object> body) {
        try {
            if (db.getDataSource() instanceof HikariDataSource hikari && !hikari.isClosed()) {
                HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
                if (pool == null) return;
                Map<String, Object> poolInfo = new LinkedHashMap<>();
                poolInfo.put("poolName", hikari.getPoolName());
                poolInfo.put("activeConnections", pool.getActiveConnections());
                poolInfo.put("idleConnections", pool.getIdleConnections());
                poolInfo.put("totalConnections", pool.getTotalConnections());
                poolInfo.put("threadsAwaiting", pool.getThreadsAwaitingConnection());
                poolInfo.put("maxPoolSize", hikari.getMaximumPoolSize());
                poolInfo.put("minIdle", hikari.getMinimumIdle());
                body.put("pool", poolInfo);
            }
        } catch (Exception e) {
            body.put("poolError", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }
}
