package com.devhub.batch.api.controller;

import com.devhub.batch.core.support.SchemaDiagnostics;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.DBType;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Admin diagnostics for the "requestManualRun failed" class of problems:
 * compares the columns actually present in the running database against the
 * columns the repository SQL expects, so a missing migration / stale H2 file
 * database is named precisely instead of surfacing as a generic 500.
 */
@RestController
@RequestMapping("/api/diagnostics")
public class DiagnosticsController {

    private final DataSet db;

    public DiagnosticsController(DataSet db) {
        this.db = db;
    }

    @GetMapping("/schema")
    @PreAuthorize("hasRole('ADMIN')")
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
}
