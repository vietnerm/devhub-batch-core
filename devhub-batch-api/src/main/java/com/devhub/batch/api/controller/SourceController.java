package com.devhub.batch.api.controller;

import com.devhub.batch.api.dto.SourceDtos.CompileResponse;
import com.devhub.batch.api.dto.SourceDtos.SaveSourceRequest;
import com.devhub.batch.api.dto.SourceDtos.SourceFileContent;
import com.devhub.batch.api.dto.SourceDtos.SourceFileMeta;
import com.devhub.batch.api.service.ProjectExporter;
import com.devhub.batch.api.service.SourceService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * REST cho mã nguồn batch trong DB (SYS_BATCH_SOURCE_FILE) — nền tảng của
 * "console IDE": soạn thảo → biên dịch → export dự án Maven.
 *
 * Đọc (list/file/export): ADMIN hoặc DBA. Ghi (save/delete/compile): chỉ
 * ADMIN — biên dịch chạy JavaCompiler trên node API nên dành cho quản trị.
 */
@RestController
@RequestMapping("/api/sources")
public class SourceController {

    private final SourceService sourceService;

    public SourceController(SourceService sourceService) {
        this.sourceService = sourceService;
    }

    /** Danh sách file nguồn của task (metadata, không kèm nội dung). */
    @GetMapping("/{taskId}")
    @PreAuthorize("hasRole('ADMIN') or hasRole('DBA')")
    public List<SourceFileMeta> list(@PathVariable Long taskId) {
        return sourceService.list(taskId);
    }

    /** Nội dung một file (?path=com/example/DemoBatch.java) — cho editor nạp về sửa. */
    @GetMapping("/{taskId}/file")
    @PreAuthorize("hasRole('ADMIN') or hasRole('DBA')")
    public SourceFileContent content(@PathVariable Long taskId, @RequestParam String path) {
        return sourceService.content(taskId, path);
    }

    /** Lưu/ghi đè một file nguồn (task phải tồn tại; ghi đè reset compile status về DRAFT). */
    @PutMapping("/{taskId}")
    @PreAuthorize("hasRole('ADMIN')")
    public SourceFileMeta save(@PathVariable Long taskId, @RequestBody SaveSourceRequest request) {
        return sourceService.save(taskId, request.filePath(), request.content());
    }

    /** Xóa một file nguồn (?path=…). Xóa task thì FK CASCADE dọn toàn bộ. */
    @DeleteMapping("/{taskId}/file")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> delete(@PathVariable Long taskId, @RequestParam String path) {
        return sourceService.deleteFile(taskId, path);
    }

    /**
     * Biên dịch toàn bộ file nguồn của task (javac in-memory + blocklist
     * bytecode + xác định entry class extends Runner). Cần image JDK — JRE
     * trả về 501 COMPILER_UNAVAILABLE.
     */
    @PostMapping("/{taskId}/compile")
    @PreAuthorize("hasRole('ADMIN')")
    public CompileResponse compile(@PathVariable Long taskId) {
        return sourceService.compile(taskId);
    }

    /**
     * Export dự án Maven chuẩn (.zip) — chỉ khi mọi file COMPILED và có
     * entry class. Response là binary attachment, không phải JSON.
     */
    @GetMapping("/{taskId}/export")
    @PreAuthorize("hasRole('ADMIN') or hasRole('DBA')")
    public ResponseEntity<byte[]> export(@PathVariable Long taskId) {
        SourceService.ExportResult result = sourceService.export(taskId);
        String fileName = ProjectExporter.slug(result.taskName()) + "-batch-project.zip";
        return ResponseEntity.status(HttpStatus.OK)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .contentType(MediaType.parseMediaType("application/zip"))
                .body(result.zipBytes());
    }
}
