package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.SourceFileDao;
import com.devhub.batch.api.dto.SourceDtos.CompileResponse;
import com.devhub.batch.api.dto.SourceDtos.SourceFileMeta;
import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.model.TaskExecutionLog;
import com.devhub.batch.core.model.WorkerInfo;
import com.devhub.batch.core.repository.TaskRepository;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import vn.io.devhub.flowsql.DataSet;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SourceService end-to-end trên H2 thật với compiler thật của JDK:
 * lưu file → biên dịch (javac in-memory + blocklist + entry detection) →
 * export zip dự án Maven. Fake TaskRepository chỉ trả task cho service kiểm
 * tra tồn tại — mọi thao tác DB đi qua SourceFileDao thật.
 */
class SourceServiceH2Test {

    private static DataSet db;
    private static SourceService service;

    private static final String SAMPLE_JOB = """
            package com.devhub.demo;

            import com.devhub.batch.core.Runner;

            public class SampleJob extends Runner {
                @Override
                public void run() throws Exception {
                    log("hello from H2 test");
                }
            }
            """;

    @BeforeAll
    static void bootstrap() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:source-service-" + System.nanoTime()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        db = new DataSet(ds);
        applySchema("/sql/h2-schema.sql");
        SourceFileDao dao = new SourceFileDao(db);
        service = new SourceService(dao, new StubTaskRepository(), new ProjectExporter());
    }

    private static void applySchema(String resource) throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                SourceServiceH2Test.class.getResourceAsStream(resource), StandardCharsets.UTF_8))) {
            StringBuilder cleaned = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("--")) continue;
                cleaned.append(line).append('\n');
            }
            for (String statement : cleaned.toString().split(";")) {
                if (!statement.isBlank()) db.execute(statement.trim());
            }
        }
    }

    private static long newTask(String name) {
        Object key = db.insert("INSERT INTO SYS_SCHEDULED_TASKS (TASK_NAME, BEAN_CLASS) VALUES (:n, :c)",
                DataSet.params("n", name, "c", "com.devhub.demo.SampleJob"));
        return ((Number) key).longValue();
    }

    /** Stub: chỉ findById được dùng bởi SourceService; phần còn lại không chạm. */
    private static final class StubTaskRepository implements TaskRepository {
        @Override
        public ScheduledTask findById(Long id) {
            if (id == null || db.queryOne("SELECT ID FROM SYS_SCHEDULED_TASKS WHERE ID = :id",
                    DataSet.params("id", id)).isEmpty()) {
                return null;
            }
            ScheduledTask task = new ScheduledTask();
            task.setId(id);
            task.setTaskName("Đồng bộ đơn hàng Demo #" + id);
            task.setBeanClass("com.devhub.demo.SampleJob");
            return task;
        }

        @Override
        public List<ScheduledTask> findAll() { throw new UnsupportedOperationException(); }
        @Override
        public List<ScheduledTask> findByStatus(String status) { throw new UnsupportedOperationException(); }
        @Override
        public List<ScheduledTask> findRunningTasks() { throw new UnsupportedOperationException(); }
        @Override
        public ScheduledTask save(ScheduledTask task) { throw new UnsupportedOperationException(); }
        @Override
        public void updateStatus(Long taskId, String status) { throw new UnsupportedOperationException(); }
        @Override
        public void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun, String status,
                                   Integer attemptCount, String workerId, String claimToken) {
            throw new UnsupportedOperationException();
        }
        @Override
        public void updateNextRunAt(Long taskId, LocalDateTime nextRunAt) { throw new UnsupportedOperationException(); }
        @Override
        public void delete(Long taskId) { throw new UnsupportedOperationException(); }
        @Override
        public String claimTask(Long taskId, String workerId, LocalDateTime staleClaimBefore) {
            throw new UnsupportedOperationException();
        }
        @Override
        public void clearTaskClaim(Long taskId) { throw new UnsupportedOperationException(); }
        @Override
        public boolean markTaskTimeout(Long taskId, String byWorkerId, String message,
                                       LocalDateTime requeueNextRun, String claimToken) {
            throw new UnsupportedOperationException();
        }
        @Override
        public void saveLog(Long taskId, String status, String result, String error) {
            throw new UnsupportedOperationException();
        }
        @Override
        public void saveExecutionLog(Long taskId, String workerId, String status, String result, String error,
                                     LocalDateTime startedAt, LocalDateTime finishedAt, long durationMs) {
            throw new UnsupportedOperationException();
        }
        @Override
        public List<TaskExecutionLog> findLogsByTaskId(Long taskId, int limit) {
            throw new UnsupportedOperationException();
        }
        @Override
        public void purgeLogsBefore(LocalDateTime before) { throw new UnsupportedOperationException(); }
        @Override
        public boolean requestManualRun(Long taskId, String runId, LocalDateTime triggerAtUtc,
                                        String triggeredBy, String paramsSnapshot) {
            throw new UnsupportedOperationException();
        }
        @Override
        public void updatePlannedNextRun(Long taskId, LocalDateTime nextRunAtUtc) {
            throw new UnsupportedOperationException();
        }
        @Override
        public List<ScheduledTask> findDueTasks(LocalDateTime dueBefore, int limit) {
            throw new UnsupportedOperationException();
        }
        @Override
        public List<ScheduledTask> findOverdueUnclaimed(LocalDateTime before, int limit) {
            throw new UnsupportedOperationException();
        }
        @Override
        public List<ScheduledTask> findPendingManualRuns(int limit) { throw new UnsupportedOperationException(); }
        @Override
        public void heartbeat(WorkerInfo worker, Long currentTaskId, String currentTaskName,
                              String status, String error) { throw new UnsupportedOperationException(); }
        @Override
        public void markWorkerOffline(String workerId) { throw new UnsupportedOperationException(); }
        @Override
        public void markStaleWorkers(LocalDateTime heartbeatOlderThan) { throw new UnsupportedOperationException(); }
    }

    @Test
    void save_rejectsBadPath_unknownTaskAndOversize() {
        long taskId = newTask("validation");
        assertThrows(ApiException.class, () -> service.save(taskId, "../escape.java", "x"));
        assertThrows(ApiException.class, () -> service.save(taskId, "com/Foo.txt", "x"));
        assertThrows(ApiException.class, () -> service.save(taskId, "com/Foo.java", "x".repeat(SourceService.MAX_FILE_BYTES + 1)));
        assertThrows(ApiException.class, () -> service.save(999_999, "com/Foo.java", "x"),
                "task không tồn tại phải bị chặn — mã nguồn gắn task thật");
    }

    @Test
    void compileHappyPath_entryClassDetected_statusCompiled() throws Exception {
        long taskId = newTask("compile-ok");
        SourceFileMeta meta = service.save(taskId, "com/devhub/demo/SampleJob.java", SAMPLE_JOB);
        assertEquals("DRAFT", meta.compileStatus());

        CompileResponse response = service.compile(taskId);
        assertTrue(response.ok(), "diagnostics: " + response.diagnostics());
        assertEquals("com.devhub.demo.SampleJob", response.entryClass());
        assertTrue(response.classNames().contains("com.devhub.demo.SampleJob"));

        SourceFileDao.SourceRow row = new SourceFileDao(db).find(taskId, "com/devhub/demo/SampleJob.java");
        assertEquals("COMPILED", row.compileStatus());
        assertNotNull(row.compiledClasses());
        assertTrue(row.entryClass() != null && row.entryClass().endsWith("SampleJob"));
        // zip .class phải chứa đúng entry
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(row.compiledClasses()))) {
            ZipEntry entry = zip.getNextEntry();
            assertNotNull(entry);
            assertEquals("com/devhub/demo/SampleJob.class", entry.getName());
        }
    }

    @Test
    void compileSyntaxError_statusErrorWithLineInLog() {
        long taskId = newTask("compile-bad");
        String broken = SAMPLE_JOB.replace("log(\"hello from H2 test\");", "log(\"thiếu dấu chấm phẩy\")");
        service.save(taskId, "com/devhub/demo/SampleJob.java", broken);

        CompileResponse response = service.compile(taskId);
        assertFalse(response.ok());
        assertFalse(response.diagnostics().isEmpty());
        assertTrue(response.diagnostics().get(0).line() > 0, "lỗi phải có số dòng cho editor");

        SourceFileDao.SourceRow row = new SourceFileDao(db).find(taskId, "com/devhub/demo/SampleJob.java");
        assertEquals("ERROR", row.compileStatus());
        assertTrue(row.compileLog().contains("dòng"));
    }

    @Test
    void compileBlocklist_marksErrorAndNeverStoresClasses() {
        long taskId = newTask("compile-blocklist");
        String execJob = SAMPLE_JOB.replace("log(\"hello from H2 test\");",
                "Runtime.getRuntime().exec(\"rm -rf /\");");
        service.save(taskId, "com/devhub/demo/SampleJob.java", execJob);

        CompileResponse response = service.compile(taskId);
        assertFalse(response.ok());
        assertFalse(response.forbiddenRefs().isEmpty(), "phải liệt kê ref cấm");
        assertTrue(response.forbiddenRefs().get(0).contains("java/lang/Runtime"));

        SourceFileDao.SourceRow row = new SourceFileDao(db).find(taskId, "com/devhub/demo/SampleJob.java");
        assertEquals("ERROR", row.compileStatus());
        assertTrue(row.compileLog().contains("blocklist"));
        assertNull(row.compiledClasses(), "class vi phạm KHÔNG được lưu lại để chạy/export");
    }

    @Test
    void export_buildsMavenProjectZip_withSourcesAndMigrations() throws Exception {
        long taskId = newTask("export-zip");
        service.save(taskId, "com/devhub/demo/SampleJob.java", SAMPLE_JOB);
        assertThrows(ApiException.class, () -> service.export(taskId),
                "chưa biên dịch (DRAFT) → chặn export");

        CompileResponse response = service.compile(taskId);
        assertTrue(response.ok(), "diagnostics: " + response.diagnostics());

        SourceService.ExportResult result = service.export(taskId);
        assertNotNull(result.zipBytes());

        boolean hasPom = false, hasReadme = false, hasSource = false, hasMigration = false, hasDocker = false;
        String pomContent = null, sourceContent = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(result.zipBytes()))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                byte[] data = zip.readAllBytes();
                switch (name) {
                    case "pom.xml" -> { hasPom = true; pomContent = new String(data, StandardCharsets.UTF_8); }
                    case "README.md" -> hasReadme = true;
                    case "config.properties" -> { /* mặt bằng config cho deploy */ }
                    case "Dockerfile" -> hasDocker = true;
                    default -> {
                        if (name.equals("src/main/java/com/devhub/demo/SampleJob.java")) {
                            hasSource = true;
                            sourceContent = new String(data, StandardCharsets.UTF_8);
                        }
                        if (name.startsWith("sql/V20260815")) hasMigration = true;
                    }
                }
            }
        }
        assertTrue(hasPom && hasReadme && hasDocker && hasSource && hasMigration,
                "zip phải đủ pom/README/config/Dockerfile/source/migration");
        assertNotNull(pomContent);
        assertTrue(pomContent.contains("com.devhub.batch.core.cli.App"), "pom phải trỏ main = CLI lõi");
        assertTrue(pomContent.contains("<artifactId>"), "artifactId slug từ task name");
        assertTrue(pomContent.contains(ProjectExporter.CORE_VERSION), "phiên bản core khớp hệ thống");
        assertEquals(SAMPLE_JOB, sourceContent, "mã nguồn trong zip phải nguyên văn từ DB");

        // pom.xml phải parse được như XML (không placeholder sót)
        javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(pomContent.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void export_requiresEntryClass() {
        long taskId = newTask("export-no-entry");
        service.save(taskId, "com/devhub/demo/OnlyHelper.java",
                "package com.devhub.demo;\npublic final class OnlyHelper {}\n");
        CompileResponse response = service.compile(taskId);
        // javac pass nhưng không có class extends Runner → ok=false
        assertFalse(response.ok());
        assertThrows(ApiException.class, () -> service.export(taskId));
    }
}
