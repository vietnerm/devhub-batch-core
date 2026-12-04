package com.devhub.batch.api.dao;

import com.devhub.batch.api.dto.SourceDtos.SourceFileMeta;
import com.devhub.batch.core.support.RowValues;
import org.springframework.stereotype.Repository;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.Rows;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static vn.io.devhub.flowsql.DataSet.params;

/**
 * Read/write model over SYS_BATCH_SOURCE_FILE (V20261204) — mã nguồn batch
 * lưu trong DB phục vụ luồng "soạn thảo trên console → biên dịch động →
 * export dự án Maven".
 *
 * FK CASCADE về SYS_SCHEDULED_TASKS: xóa task là mã nguồn biến mất ở tầng DB
 * (không cần hook trong TaskService). FILE_CONTENT/COMPILED_CLASSES chỉ được
 * nạp trong {@link SourceRow} — list metadata không kéo BLOB/LONGTEXT.
 */
@Repository
public class SourceFileDao {

    /** Giới hạn số file nguồn mỗi task — service kiểm tra trước khi insert. */
    public static final int MAX_FILES_PER_TASK = 20;

    private final DataSet db;

    public SourceFileDao(DataSet db) {
        this.db = db;
    }

    /** Full row — chỉ dùng trong service; content/classes nạp đắt. */
    public record SourceRow(
            long id, long taskId, String filePath, String content, String contentHash,
            String entryClass, String compileStatus, String compileLog,
            byte[] compiledClasses, LocalDateTime compiledAt, LocalDateTime updatedAt) {}

    public List<SourceFileMeta> listMeta(long taskId) {
        List<SourceFileMeta> items = new ArrayList<>();
        for (Map<String, Object> row : db.query(
                "SELECT ID, TASK_ID, FILE_PATH, CONTENT_HASH, ENTRY_CLASS, COMPILE_STATUS, "
                        + "COMPILE_LOG, COMPILED_AT, UPDATED_AT, LENGTH(FILE_CONTENT) AS CONTENT_BYTES "
                        + "FROM SYS_BATCH_SOURCE_FILE WHERE TASK_ID = :taskId ORDER BY FILE_PATH",
                params("taskId", taskId))) {
            items.add(new SourceFileMeta(
                    Rows.getLong(row, "ID", 0), Rows.getLong(row, "TASK_ID", 0),
                    Rows.str(row, "FILE_PATH"), Rows.str(row, "CONTENT_HASH"),
                    Rows.getLong(row, "CONTENT_BYTES", 0), Rows.str(row, "ENTRY_CLASS"),
                    Rows.str(row, "COMPILE_STATUS"), Rows.str(row, "COMPILE_LOG"),
                    RowValues.asLocalDateTime(Rows.get(row, "COMPILED_AT")),
                    RowValues.asLocalDateTime(Rows.get(row, "UPDATED_AT"))));
        }
        return items;
    }

    public SourceRow find(long taskId, String filePath) {
        List<Map<String, Object>> rows = db.query(
                "SELECT ID, TASK_ID, FILE_PATH, FILE_CONTENT, CONTENT_HASH, ENTRY_CLASS, "
                        + "COMPILE_STATUS, COMPILE_LOG, COMPILED_CLASSES, COMPILED_AT, UPDATED_AT "
                        + "FROM SYS_BATCH_SOURCE_FILE WHERE TASK_ID = :taskId AND FILE_PATH = :filePath",
                params("taskId", taskId, "filePath", filePath));
        return rows.stream().findFirst().map(SourceFileDao::fromRow).orElse(null);
    }

    public List<SourceRow> listFull(long taskId) {
        List<SourceRow> items = new ArrayList<>();
        for (Map<String, Object> row : db.query(
                "SELECT ID, TASK_ID, FILE_PATH, FILE_CONTENT, CONTENT_HASH, ENTRY_CLASS, "
                        + "COMPILE_STATUS, COMPILE_LOG, COMPILED_CLASSES, COMPILED_AT, UPDATED_AT "
                        + "FROM SYS_BATCH_SOURCE_FILE WHERE TASK_ID = :taskId ORDER BY FILE_PATH",
                params("taskId", taskId))) {
            items.add(fromRow(row));
        }
        return items;
    }

    public long countByTask(long taskId) {
        return Rows.getLong(db.queryOne("SELECT COUNT(*) AS N FROM SYS_BATCH_SOURCE_FILE WHERE TASK_ID = :taskId",
                params("taskId", taskId)).orElse(Map.of()), "N", 0);
    }

    public void insert(long taskId, String filePath, String content, String contentHash) {
        db.insert("INSERT INTO SYS_BATCH_SOURCE_FILE (TASK_ID, FILE_PATH, FILE_CONTENT, CONTENT_HASH) "
                        + "VALUES (:taskId, :filePath, :content, :contentHash)",
                params("taskId", taskId, "filePath", filePath,
                        "content", content, "contentHash", contentHash));
    }

    /** Ghi đè nội dung — mọi kết quả compile cũ hết hiệu lực (về DRAFT). */
    public void updateContent(long taskId, String filePath, String content, String contentHash) {
        db.execute("UPDATE SYS_BATCH_SOURCE_FILE SET FILE_CONTENT = :content, CONTENT_HASH = :contentHash, "
                        + "COMPILE_STATUS = 'DRAFT', ENTRY_CLASS = NULL, COMPILE_LOG = NULL, "
                        + "COMPILED_CLASSES = NULL, COMPILED_AT = NULL, UPDATED_AT = CURRENT_TIMESTAMP "
                        + "WHERE TASK_ID = :taskId AND FILE_PATH = :filePath",
                params("taskId", taskId, "filePath", filePath,
                        "content", content, "contentHash", contentHash));
    }

    /** Lưu kết quả compile của MỘT file (zip .class riêng cho file đó). */
    public void updateCompileResult(long id, String entryClass, String status,
                                    String compileLog, byte[] compiledClasses) {
        db.execute("UPDATE SYS_BATCH_SOURCE_FILE SET ENTRY_CLASS = :entryClass, COMPILE_STATUS = :status, "
                        + "COMPILE_LOG = :compileLog, COMPILED_CLASSES = :classes, COMPILED_AT = CURRENT_TIMESTAMP, "
                        + "UPDATED_AT = CURRENT_TIMESTAMP WHERE ID = :id",
                params("entryClass", entryClass, "status", status,
                        "compileLog", compileLog, "classes", compiledClasses, "id", id));
    }

    /** Returns 1 khi có row bị xóa, 0 khi file không tồn tại (race-safe theo rowcount). */
    public int delete(long taskId, String filePath) {
        return db.execute("DELETE FROM SYS_BATCH_SOURCE_FILE "
                        + "WHERE TASK_ID = :taskId AND FILE_PATH = :filePath",
                params("taskId", taskId, "filePath", filePath));
    }

    /* --- map row --- */

    /** Rows.* đọc column case-insensitive — portable H2 (lowercase) / MySQL (uppercase). */
    private static SourceRow fromRow(Map<String, Object> row) {
        return new SourceRow(
                Rows.getLong(row, "ID", 0),
                Rows.getLong(row, "TASK_ID", 0),
                Rows.str(row, "FILE_PATH"),
                Rows.str(row, "FILE_CONTENT"),
                Rows.str(row, "CONTENT_HASH"),
                Rows.str(row, "ENTRY_CLASS"),
                Rows.str(row, "COMPILE_STATUS"),
                Rows.str(row, "COMPILE_LOG"),
                asBytes(Rows.get(row, "COMPILED_CLASSES")),
                RowValues.asLocalDateTime(Rows.get(row, "COMPILED_AT")),
                RowValues.asLocalDateTime(Rows.get(row, "UPDATED_AT")));
    }

    /**
     * BLOB column: MySQL driver trả byte[] trực tiếp; H2 trả java.sql.Blob —
     * chuẩn hóa về byte[] ở một chỗ duy nhất.
     */
    private static byte[] asBytes(Object v) {
        if (v == null) return null;
        if (v instanceof byte[] b) return b;
        if (v instanceof java.sql.Blob blob) {
            try {
                return blob.getBytes(1, (int) blob.length());
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException("Không đọc được COMPILED_CLASSES blob", e);
            }
        }
        throw new IllegalStateException("Kiểu bất ngờ cho COMPILED_CLASSES: " + v.getClass());
    }

    /** Helper cho service: gom map filePath → content theo thứ tự ổn định. */
    public Map<String, String> contentByPath(List<SourceRow> rows) {
        Map<String, String> out = new LinkedHashMap<>();
        for (SourceRow r : rows) out.put(r.filePath(), r.content());
        return out;
    }
}
