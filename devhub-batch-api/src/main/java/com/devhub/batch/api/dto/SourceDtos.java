package com.devhub.batch.api.dto;

import java.time.LocalDateTime;
import java.util.List;

public final class SourceDtos {

    private SourceDtos() {}

    /** Metadata một file nguồn của task (list endpoint — không kèm nội dung). */
    public record SourceFileMeta(
            Long id, Long taskId, String filePath, String contentHash, Long contentBytes,
            String entryClass, String compileStatus, String compileLog,
            LocalDateTime compiledAt, LocalDateTime updatedAt) {}

    /** Body của PUT /api/sources/{taskId}. */
    public record SaveSourceRequest(String filePath, String content) {}

    /** Nội dung một file (GET ?path=…) — cho editor nạp về để sửa. */
    public record SourceFileContent(
            Long id, String filePath, String content, String contentHash,
            String compileStatus, String compileLog, String entryClass, LocalDateTime updatedAt) {}

    /** Một lỗi/cảnh báo biên dịch theo dòng/cột — editor hiển thị đúng vị trí. */
    public record SourceDiagnostic(
            String filePath, long line, long column, String message, String code) {}

    /**
     * Response của POST /api/sources/{taskId}/compile.
     * ok = javac qua; khi ok vẫn có thể có forbiddenRefs (mã gọi lớp cấm bị
     * chặn ở lớp quét bytecode) — lúc đó ok=false và diagnostics rỗng.
     */
    public record CompileResponse(
            boolean ok, String entryClass, List<SourceDiagnostic> diagnostics,
            List<String> forbiddenRefs, List<String> classNames, int fileCount) {}
}
