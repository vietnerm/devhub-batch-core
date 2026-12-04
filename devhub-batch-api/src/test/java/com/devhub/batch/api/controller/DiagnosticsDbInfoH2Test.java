package com.devhub.batch.api.controller;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.DBType;

import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Trang "DBA" của console dùng 2 endpoint diagnostics: schema (cột thiếu)
 * và dbinfo (metadata + pool). Test chạy trên H2 thật: dbinfo không được ném
 * lỗi trên DB trống, không rò mật khẩu trong JDBC URL, và CẢ HAI endpoint
 * phải khai báo quyền ADMIN hoặc DBA (DBA chỉ đọc diagnostics).
 */
class DiagnosticsDbInfoH2Test {

    private static DataSet db;
    private static DiagnosticsController controller;

    @BeforeAll
    static void bootstrap() {
        JdbcDataSource ds = new JdbcDataSource();
        String url = "jdbc:h2:mem:dbinfo-" + System.nanoTime()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1";
        ds.setURL(url);
        ds.setUser("sa");
        ds.setPassword("");
        db = new DataSet(ds).dbType(DBType.H2);
        controller = new DiagnosticsController(db);
    }

    @Test
    void dbInfo_exposesMetadataWithoutThrowingOnEmptyDb() {
        Map<String, Object> body = controller.dbInfo();
        assertEquals("H2", body.get("dbType"));
        assertFalse(body.containsKey("metadataError"), "không được có metadataError: " + body.get("metadataError"));
        assertTrue(String.valueOf(body.get("productName")).contains("H2"));
        assertNotNull(body.get("productVersion"));
        assertNotNull(body.get("driverName"));
        assertEquals("SA", String.valueOf(body.get("connectionUser")).toUpperCase());
        assertNotNull(body.get("jdbcUrl"));
        // JdbcDataSource test không phải Hikari → không có key pool, nhưng cũng không lỗi.
        assertFalse(body.containsKey("poolError"));
    }

    @Test
    void dbInfo_masksSecretsInJdbcUrl() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:dbinfo-secret-" + System.nanoTime()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1;PASSWORD=abc123");
        ds.setPassword("top-secret");
        DiagnosticsController secretController = new DiagnosticsController(new DataSet(ds).dbType(DBType.H2));
        Map<String, Object> body = secretController.dbInfo();
        String url = String.valueOf(body.get("jdbcUrl"));
        assertFalse(url.contains("top-secret"), "mật khẩu connection không được lọt vào response");
        assertFalse(url.contains("abc123"), "password trong URL phải bị che");
    }

    @Test
    void schema_stillVerifiesAndNamesMissingColumns() {
        Map<String, Object> body = controller.schema();
        assertEquals("H2", body.get("dbType"));
        assertEquals(false, body.get("schemaOk"), "DB trống phải báo thiếu schema");
        assertFalse(((java.util.List<?>) body.get("missingColumns")).isEmpty());
        assertNotNull(body.get("guidance"));
    }

    @Test
    void bothEndpoints_allowAdminOrDba_notJustAdmin() throws Exception {
        for (String methodName : new String[]{"schema", "dbInfo"}) {
            Method m = DiagnosticsController.class.getMethod(methodName);
            PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
            assertNotNull(pre, methodName + " phải có @PreAuthorize");
            assertTrue(pre.value().contains("hasRole('ADMIN')"), methodName + " cho ADMIN");
            assertTrue(pre.value().contains("hasRole('DBA')"), methodName + " cho DBA (menu DBA mới của console)");
        }
    }
}
