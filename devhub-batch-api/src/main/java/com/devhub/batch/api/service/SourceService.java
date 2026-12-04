package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.SourceFileDao;
import com.devhub.batch.api.dao.SourceFileDao.SourceRow;
import com.devhub.batch.api.dto.SourceDtos.CompileResponse;
import com.devhub.batch.api.dto.SourceDtos.SourceDiagnostic;
import com.devhub.batch.api.dto.SourceDtos.SourceFileContent;
import com.devhub.batch.api.dto.SourceDtos.SourceFileMeta;
import com.devhub.batch.api.dyn.ClassBytecodeScanner;
import com.devhub.batch.api.dyn.DynamicCompiler;
import com.devhub.batch.api.dyn.DynamicCompiler.CompileDiagnostic;
import com.devhub.batch.api.dyn.DynamicCompiler.CompileOutput;
import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.repository.TaskRepository;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Orchestration cho mã nguồn batch trong DB: lưu file, biên dịch động,
 * export dự án Maven.
 *
 * Luồng "deploy là chạy được":
 *   PUT file (DRAFT) → POST compile (javac in-memory → quét blocklist bytecode
 *   → xác định class extends Runner → lưu zip .class + status) → GET export
 *   (chỉ khi mọi file COMPILED và có entry class).
 *
 * Bảo mật (đọc kỹ — đây là hàng rào GUARD, không phải sandbox):
 *  - Endpoint ghi chỉ ADMIN.
 *  - Annotation processing tắt; --release 21 khớp baseline hệ thống.
 *  - Blocklist bytecode: chặn spawn process / ghi file / network listener /
 *    System.exit ngay sau compile, KHÔNG nạp class (static init không chạy).
 *  - Giới hạn còn lại: mã hợp lệ có thể gián tiếp chạm I/O qua API không bị
 *    liệt kê; thực thi job động trên worker là giai đoạn tiếp theo.
 */
@Service
public class SourceService {

    /** Giới hạn kích thước 1 file nguồn (UTF-8 bytes). */
    public static final int MAX_FILE_BYTES = 512 * 1024;

    /** Superclass mà mọi job batch phải kế thừa (contract của lõi). */
    private static final String RUNNER_INTERNAL = "com/devhub/batch/core/Runner";

    private static final Pattern PATH_PATTERN = Pattern.compile("^[A-Za-z0-9_$][A-Za-z0-9_$/.-]*\\.java$");

    private final SourceFileDao dao;
    private final TaskRepository taskRepository;
    private final ProjectExporter projectExporter;

    public SourceService(SourceFileDao dao, TaskRepository taskRepository, ProjectExporter projectExporter) {
        this.dao = dao;
        this.taskRepository = taskRepository;
        this.projectExporter = projectExporter;
    }

    /* --- đọc --- */

    public List<SourceFileMeta> list(long taskId) {
        requireTask(taskId);
        return dao.listMeta(taskId);
    }

    public SourceFileContent content(long taskId, String filePath) {
        requireTask(taskId);
        SourceRow row = requireFile(taskId, filePath);
        return new SourceFileContent(row.id(), row.filePath(), row.content(), row.contentHash(),
                row.compileStatus(), row.compileLog(), row.entryClass(), row.updatedAt());
    }

    /* --- ghi --- */

    public SourceFileMeta save(long taskId, String filePath, String content) {
        requireTask(taskId);
        String path = normalizePath(filePath);
        if (content == null) throw ApiException.badRequest("Thiếu nội dung file nguồn");
        if (content.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            throw ApiException.badRequest(
                    "File nguồn vượt giới hạn " + (MAX_FILE_BYTES / 1024) + "KB — tách thành nhiều file");
        }
        boolean exists = dao.find(taskId, path) != null;
        if (!exists && dao.countByTask(taskId) >= SourceFileDao.MAX_FILES_PER_TASK) {
            throw ApiException.conflict("Task đã có tối đa " + SourceFileDao.MAX_FILES_PER_TASK
                    + " file nguồn — xóa bớt trước khi thêm");
        }
        String hash = sha256Hex(content);
        if (exists) {
            dao.updateContent(taskId, path, content, hash);
        } else {
            dao.insert(taskId, path, content, hash);
        }
        return toMeta(dao.find(taskId, path));
    }

    public Map<String, Object> deleteFile(long taskId, String filePath) {
        requireTask(taskId);
        String path = normalizePath(filePath);
        int removed = dao.delete(taskId, path);
        return Map.of("deleted", removed == 1 ? path : null, "files", removed);
    }

    /* --- biên dịch --- */

    public CompileResponse compile(long taskId) {
        requireTask(taskId);
        List<SourceRow> rows = dao.listFull(taskId);
        if (rows.isEmpty()) {
            throw ApiException.badRequest("Task chưa có file nguồn — lưu mã nguồn trước khi biên dịch");
        }

        CompileOutput output;
        try {
            output = DynamicCompiler.compile(dao.contentByPath(rows));
        } catch (IllegalStateException e) {
            // JRE không có ToolProvider compiler — trạng thái triển khai rõ ràng
            throw new ApiException(501, e.getMessage(), "COMPILER_UNAVAILABLE");
        }

        Map<String, List<CompileDiagnostic>> diagsByFile = new LinkedHashMap<>();
        for (CompileDiagnostic d : output.diagnostics()) {
            diagsByFile.computeIfAbsent(d.filePath(), k -> new ArrayList<>()).add(d);
        }

        List<String> forbiddenRefs = new ArrayList<>();
        List<String> classNames = new ArrayList<>();
        String entryClass = null;
        boolean allCompiled = true;

        for (SourceRow row : rows) {
            List<CompileDiagnostic> diags = diagsByFile.getOrDefault(row.filePath(), List.of());
            List<CompileDiagnostic> errors = diags.stream().filter(CompileDiagnostic::isError).toList();
            if (!errors.isEmpty()) {
                dao.updateCompileResult(row.id(), null, "ERROR", renderLog(diags), null);
                allCompiled = false;
                continue;
            }
            // Lỗi lỗi không có: gom .class sinh ra từ đúng file này.
            Map<String, byte[]> fileClasses = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : output.classToSource().entrySet()) {
                if (row.filePath().equals(e.getValue())) {
                    fileClasses.put(e.getKey(), output.classes().get(e.getKey()));
                }
            }

            // Blocklist bytecode + xác định entry class (không nạp class —
            // parse constant pool, static initializer không chạy).
            List<ClassBytecodeScanner.ForbiddenHit> hits = new ArrayList<>();
            String fileEntry = null;
            StringBuilder info = new StringBuilder();
            for (Map.Entry<String, byte[]> c : fileClasses.entrySet()) {
                try {
                    hits.addAll(ClassBytecodeScanner.forbiddenReferences(c.getValue()));
                    ClassBytecodeScanner.ClassInfo info1 = ClassBytecodeScanner.parse(c.getValue());
                    if (fileEntry == null && RUNNER_INTERNAL.equals(info1.superName()) && !info1.isAbstract()) {
                        fileEntry = c.getKey();
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("Class bytes hỏng sau compile: " + c.getKey(), e);
                }
            }
            if (!hits.isEmpty()) {
                List<String> fileHits = new ArrayList<>();
                for (ClassBytecodeScanner.ForbiddenHit h : hits) {
                    fileHits.add(h.kind() + " " + h.ref());
                    forbiddenRefs.add(h.kind() + " " + h.ref());
                }
                dao.updateCompileResult(row.id(), null, "ERROR",
                        "Vi phạm blocklist bảo mật:\n" + String.join("\n", fileHits), null);
                allCompiled = false;
                continue;
            }
            classNames.addAll(fileClasses.keySet());
            if (entryClass == null && fileEntry != null) entryClass = fileEntry;
            String log = renderLog(diags);
            if (fileEntry != null) {
                info.append("entry class: ").append(fileEntry).append('\n');
            }
            dao.updateCompileResult(row.id(), fileEntry, "COMPILED",
                    log + info, zipBytes(fileClasses));
        }

        return new CompileResponse(allCompiled && entryClass != null, entryClass,
                output.diagnostics().stream()
                        .map(d -> new SourceDiagnostic(d.filePath(), d.line(), d.column(),
                                d.message(), d.code()))
                        .toList(),
                List.copyOf(forbiddenRefs), List.copyOf(classNames), rows.size());
    }

    /* --- export --- */

    public ExportResult export(long taskId) {
        ScheduledTask task = requireTask(taskId);
        List<SourceRow> rows = dao.listFull(taskId);
        for (SourceRow row : rows) {
            if (!"COMPILED".equals(row.compileStatus())) {
                throw ApiException.conflict("File '" + row.filePath()
                        + "' chưa biên dịch thành công (" + row.compileStatus()
                        + ") — chạy Biên dịch trước khi export để đảm bảo dự án chạy được");
            }
        }
        boolean hasEntry = rows.stream().anyMatch(r -> r.entryClass() != null && !r.entryClass().isBlank());
        if (!hasEntry) {
            throw ApiException.conflict(
                    "Không có class extends Runner trong mã nguồn của task — không có job để chạy");
        }
        byte[] zip = projectExporter.export(task.getTaskName(), rows);
        return new ExportResult(task.getTaskName(), zip);
    }

    /** Zip bytes + tên file gợi ý cho Content-Disposition. */
    public record ExportResult(String taskName, byte[] zipBytes) {}

    /* --- helpers --- */

    private ScheduledTask requireTask(long taskId) {
        ScheduledTask task = taskRepository.findById(taskId);
        if (task == null) {
            throw ApiException.notFound("Task #" + taskId + " không tồn tại — mã nguồn phải gắn với task thật");
        }
        return task;
    }

    private SourceRow requireFile(long taskId, String filePath) {
        String path = normalizePath(filePath);
        SourceRow row = dao.find(taskId, path);
        if (row == null) {
            throw ApiException.notFound("Không tìm thấy file '" + path + "' của task #" + taskId);
        }
        return row;
    }

    /** Chuẩn hóa đường dẫn file nguồn: dấu "/" tách package, cấm path traversal. */
    static String normalizePath(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.badRequest("Thiếu đường dẫn file (.java)");
        }
        String path = raw.trim().replace('\\', '/');
        if (path.startsWith("/") || path.contains("..") || path.contains("//")) {
            throw ApiException.badRequest("Đường dẫn file nguồn không hợp lệ: " + raw);
        }
        if (!PATH_PATTERN.matcher(path).matches()) {
            throw ApiException.badRequest(
                    "FILE_PATH phải dạng package/Foo.java (ký tự [A-Za-z0-9_$/.-]): " + raw);
        }
        return path;
    }

    static String sha256Hex(String content) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            return com.devhub.batch.core.crypto.HexCodec.encode(
                    md.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 luôn khả dụng trên JDK", e);
        }
    }

    private static String renderLog(List<CompileDiagnostic> diags) {
        StringBuilder sb = new StringBuilder();
        for (CompileDiagnostic d : diags) {
            sb.append(d.isError() ? "[ERROR] " : "[WARN] ")
                    .append("dòng ").append(d.line()).append(", cột ").append(d.column())
                    .append(": ").append(d.message()).append('\n');
        }
        return sb.toString();
    }

    /** Nén các .class của MỘT file nguồn thành zip (lưu cột COMPILED_CLASSES). */
    static byte[] zipBytes(Map<String, byte[]> classes) {
        if (classes.isEmpty()) return null;
        try (ByteArrayOutputStream buffer = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, byte[]> e : classes.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey().replace('.', '/') + ".class"));
                zip.write(e.getValue());
                zip.closeEntry();
            }
            zip.finish();
            return buffer.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Không thể nén class bytes: " + e.getMessage(), e);
        }
    }

    private static SourceFileMeta toMeta(SourceRow row) {
        return new SourceFileMeta(row.id(), row.taskId(), row.filePath(), row.contentHash(),
                row.content() == null ? 0 : (long) row.content().getBytes(StandardCharsets.UTF_8).length,
                row.entryClass(), row.compileStatus(), row.compileLog(),
                row.compiledAt(), row.updatedAt());
    }
}
