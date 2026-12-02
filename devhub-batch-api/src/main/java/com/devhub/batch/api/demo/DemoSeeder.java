package com.devhub.batch.api.demo;

import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.repository.TaskRepository;
import com.devhub.batch.core.support.Times;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import com.devhub.batch.api.demo.DemoHelloJob;
import com.devhub.batch.api.GO.A4.GOA4_0200.DemoDocReminderJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1301.DemoCatalogCleanupJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1302.DemoOrderSyncJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1303.DemoFullIndexJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1304.DemoFullLoadJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1305.DemoPriceImportJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1306.DemoInvoiceExporterJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1307.DemoPartnerReconcileJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1308.DemoSupplierFeedJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1309.DemoDocumentArchiveJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1401.DemoCatalogPurgeJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1401.DemoCatalogRebuildJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1401.DemoInsuranceJob;
import com.devhub.batch.api.ZZ.A0.ZZA0_1401.DemoSundayCleanupJob;

import vn.io.devhub.flowsql.DataSet;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Demo profile seeder (H2). The ops console job board builds its folder tree
 * from the JOB PACKAGE (JobTaxonomy), so every seeded task points at a job
 * class placed in the production package convention
 * com.devhub.batch.api.<SITE>.<SYSTEM>.<FUNCTION>.*:
 *
 *   GO → A4 → GOA4_0200 (1 task,  Error)
 *   ZZ → A0 → ZZA0_13xx (9 tasks: 4 COMPLETED, 3 SCHEDULED, 1 ERROR, 1 TIMEOUT, 1 DEAD)
 *   ZZ → A0 → ZZA0_1401 (4 tasks: 1 COMPLETED, 1 SCHEDULED, 2 ERROR)
 *   DEMO site via com.devhub.batch.api.demo.DemoHelloJob (1 welcome task)
 *
 * = 15 tasks (5 COMPLETED / 3 SCHEDULED / 4 ERROR / 1 TIMEOUT / 1 DEAD / +1
 * welcome COMPLETED), ~600 execution log rows over the last 24h and 4 fake
 * worker rows. The API's own scheduler worker additionally registers itself
 * via the real heartbeat loop.
 */
@Profile("demo")
@Component
@Order(1)
public class DemoSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoSeeder.class);

    private final TaskRepository repo;
    private final DataSet db;

    public DemoSeeder(TaskRepository repo, DataSet db) {
        this.repo = repo;
        this.db = db;
    }

    @Override
    public void run(ApplicationArguments args) {
        Object taskCount = db.queryScalar("SELECT COUNT(*) FROM SYS_SCHEDULED_TASKS", DataSet.params());
        if (taskCount instanceof Number n && n.longValue() > 0) {
            log.info("event=demo.seed_skipped tasks={}", n.longValue());
            return;
        }
        List<ScheduledTask> seeded = seedTasks();
        seedExecutionLogs(seeded);
        seedFakeWorkers();
        log.info("event=demo.seeded tasks={} logs=600 workers=4", seeded.size());
    }

    private List<ScheduledTask> seedTasks() {
        List<ScheduledTask> tasks = new ArrayList<>();

        // --- DEMO branch: the canonical package example -------------------------
        tasks.add(once("DEMO_Welcome_Hello", "DEMO_WELCOME", "Demo hello — nhánh site từ package",
                DemoHelloJob.class, LocalDateTime.now().minusHours(5),
                "Ví dụ chuẩn package: beanClass com.devhub.batch.api.demo.DemoHelloJob "
                        + "→ nhánh site DEMO suy trực tiếp từ package.", "COMPLETED"));

        // --- GO branch: document reminder that keeps failing -------------------
        tasks.add(recurring("GOA4_0200_Daily_Document_Reminder", "GOA4_0200", "Nhắc tài liệu hằng ngày",
                DemoDocReminderJob.class, "0 30 3 * * *", "FIRE_NOW", 5,
                "Cập nhật bảng giá giấy lưới từ luồng quản-hàn và hệ thống kê đầu ngày. "
                        + "Mọi gói gửi đi đều được đối chiếu với hệ thống trước khi phát nhắc cho đơn vị.",
                true, "ERROR"));

        // --- ZZ → A0 → ZZA0_1300 (9 tasks) --------------------------------------
        tasks.add(once("ZZA0_1301_Catalog_Cleanup", "ZZA0_1301", "Dọn dẹp catalog",
                DemoCatalogCleanupJob.class, LocalDateTime.now().minusHours(20),
                "Dọn dẹp bản ghi catalog quá hạn giữ theo chính sách retention 30 ngày.", "COMPLETED"));
        tasks.add(recurring("ZZA0_1302_Sched_Advocin_Daily", "ZZA0_1302", "Đồng bộ Advocin mỗi ngày",
                DemoOrderSyncJob.class, "0 0 4 * * *", "FIRE_NOW", 3,
                "Đồng bộ danh mục Advocin từ hệ thống nguồn sang kho staging lúc 04:00 sáng.",
                false, "SCHEDULED",
                "{\"batchSize\": 500, \"endpoint\": \"https://advocin.example/api/v2\", \"dryRun\": false}"));
        tasks.add(once("ZZA0_1303_Catalog_BR_FullIndex", "ZZA0_1303", "Rebuild full index catalog",
                DemoFullIndexJob.class, LocalDateTime.now().minusHours(16),
                "Rebuild toàn bộ chỉ mục tìm kiếm catalog sau đợt đổi schema phân loại.",
                "ERROR"));
        tasks.add(once("ZZA0_1304_Catalog_Exec_FullLoad", "ZZA0_1304", "Full load catalog",
                DemoFullLoadJob.class, LocalDateTime.now().minusHours(14),
                "Nạp đè toàn bộ dữ liệu catalog từ nguồn chính thức — chạy lần lượt theo khối.",
                "TIMEOUT"));
        tasks.add(recurring("ZZA0_1305_Price_Import_Daily", "ZZA0_1305", "Nhập bảng giá mỗi ngày",
                DemoPriceImportJob.class, "0 15 2 * * *", "FIRE_NOW", 3,
                "Nhập bảng giá giấy lưới từ luồng quản-hàn; cập nhật hệ thống kê đầu ngày.",
                false, "SCHEDULED",
                "{\"batchSize\": 200, \"source\": \"quan-han\", \"apiTokenRef\": \"vault:price-import/token\", \"retryMinutes\": 5}"));
        tasks.add(once("ZZA0_1306_Invoice_Exporter", "ZZA0_1306", "Xuất hóa đơn",
                DemoInvoiceExporterJob.class, LocalDateTime.now().minusHours(10),
                "Xuất lô hóa đơn chờ xử lý sang hệ thống kế toán, đóng gói theo ngày chạy.",
                "COMPLETED"));
        tasks.add(once("ZZA0_1307_Partner_Reconcile", "ZZA0_1307", "Đối soát đối tác",
                DemoPartnerReconcileJob.class, LocalDateTime.now().minusHours(8),
                "Đối soát số dư giao dịch với cổng đối tác cuối ngày, phát sinh biên lai sai lệch.",
                "COMPLETED"));
        tasks.add(recurring("ZZA0_1308_Supplier_Feed_Dead", "ZZA0_1308", "Nạp feed nhà cung cấp (dead)",
                DemoSupplierFeedJob.class, "0 40 5 * * *", "FIRE_NOW", 1,
                "Task hết số lần retry — trạng thái DEAD (chính sách retry mới của core).",
                true, "DEAD"));
        tasks.add(once("ZZA0_1309_Document_Archive", "ZZA0_1309", "Lưu trữ tài liệu",
                DemoDocumentArchiveJob.class, LocalDateTime.now().minusHours(6),
                "Đóng gói và lưu trữ tài liệu đã xử lý xuống kho lạnh theo tháng.", "COMPLETED"));

        // --- ZZ → A0 → ZZA0_1401 (4 tasks) --------------------------------------
        tasks.add(once("ZZA0_1401_Catalog_Cleanup_Sunday", "ZZA0_1401", "Dọn catalog chủ nhật",
                DemoSundayCleanupJob.class, LocalDateTime.now().minusHours(26),
                "Dọn dẹp catalog theo kế hoạch chủ nhật — gộp cùng lịch với bảo trì tuần.",
                "COMPLETED"));
        tasks.add(recurring("ZZA0_1401_Sched_Insurance_Cron", "ZZA0_1401", "Lịch bảo hiểm tuần tự",
                DemoInsuranceJob.class, "0 0 6 * * MON-FRI", "SKIP_TO_NEXT", 2,
                "Chạy đối chiếu hồ sơ bảo hiểm các ngày trong tuần — misfire SKIP_TO_NEXT.",
                false, "SCHEDULED",
                "{\"branchCodes\": [\"HN1\", \"HCM2\"], \"notificationEmail\": \"ops@devhub.local\"}"));
        tasks.add(once("ZZA0_1401_Catalog_BR_Rebuild", "ZZA0_1401", "Rebuild BR catalog",
                DemoCatalogRebuildJob.class, LocalDateTime.now().minusHours(11),
                "Rebuild chỉ mục BR cho nhánh catalog thương mại sau nâng cấp hệ thống.",
                "ERROR"));
        tasks.add(once("ZZA0_1401_Catalog_Exec_Purge", "ZZA0_1401", "Purge catalog exec",
                DemoCatalogPurgeJob.class, LocalDateTime.now().minusHours(9),
                "Xóa sạch bảng tạm exec catalog sau khi kết thúc kỳ báo cáo tháng.",
                "ERROR"));

        // Mark seeded terminal statuses explicitly (dispatch never touches
        // non-SCHEDULED rows, so these stay put for a deterministic board).
        for (ScheduledTask task : tasks) {
            repo.save(task);
            if (!"SCHEDULED".equals(task.getStatus())) {
                repo.updateStatus(task.getId(), task.getStatus());
            }
        }
        return tasks;
    }

    private ScheduledTask recurring(String taskName, String functionCode, String functionName,
                                    Class<?> beanClass, String cron, String misfire, int priority,
                                    String description, boolean requeue, String status) {
        return recurring(taskName, functionCode, functionName, beanClass, cron, misfire, priority,
                description, requeue, status, null);
    }

    private ScheduledTask recurring(String taskName, String functionCode, String functionName,
                                    Class<?> beanClass, String cron, String misfire, int priority,
                                    String description, boolean requeue, String status, String parameters) {
        ScheduledTask task = new ScheduledTask();
        task.setTaskName(taskName);
        task.setFunctionCode(functionCode);
        task.setFunctionName(functionName);
        task.setBeanClass(beanClass.getName());
        task.setScheduleType("RECURRING");
        task.setCronExpression(cron);
        task.setTimezone("Asia/Ho_Chi_Minh");
        task.setMisfirePolicy(misfire);
        task.setPriority(priority);
        task.setDescription(description);
        task.setRequeueOnFailure(requeue);
        task.setTimeoutSeconds(60);
        task.setStatus(status);
        task.setParameters(parameters);
        return task;
    }

    private ScheduledTask once(String taskName, String functionCode, String functionName,
                               Class<?> beanClass, LocalDateTime scheduledTime,
                               String description, String status) {
        ScheduledTask task = new ScheduledTask();
        task.setTaskName(taskName);
        task.setFunctionCode(functionCode);
        task.setFunctionName(functionName);
        task.setBeanClass(beanClass.getName());
        task.setScheduleType("ONCE");
        task.setScheduledTime(scheduledTime);
        task.setTimezone("Asia/Ho_Chi_Minh");
        task.setMisfirePolicy("FIRE_NOW");
        task.setPriority(0);
        task.setDescription(description);
        task.setTimeoutSeconds(60);
        task.setStatus(status);
        return task;
    }

    private void seedExecutionLogs(List<ScheduledTask> tasks) {
        String sql = "INSERT INTO SYS_TASK_EXECUTION_LOGS "
                + "(TASK_ID, WORKER_ID, STATUS, RESULT, ERROR_MESSAGE, EXECUTED_AT, STARTED_AT, FINISHED_AT, DURATION_MS) "
                + "VALUES (:taskId,:workerId,:status,:result,:errorMessage,:executedAt,:startedAt,:finishedAt,:durationMs)";
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        String[] workers = {"devhub-batch-stag", "demo-worker-02"};
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<Long, LocalDateTime> lastRunByTask = new HashMap<>();

        for (ScheduledTask task : tasks) {
            // Frequent-history for the four "live" tasks, lighter for the rest.
            int count = List.of("GOA4_0200_Daily_Document_Reminder", "ZZA0_1302_Sched_Advocin_Daily",
                    "ZZA0_1305_Price_Import_Daily", "ZZA0_1401_Sched_Insurance_Cron").contains(task.getTaskName())
                    ? 120 : 40;

            // The most recent roll decides the "Last failed/run" line on cards.
            String lastStatus = terminalLogStatus(task.getStatus());
            LocalDateTime mostRecent = Times.nowUtc().minusMinutes(2);
            for (int i = 0; i < count; i++) {
                LocalDateTime executedAt = i == 0
                        ? mostRecent
                        : Times.nowUtc().minusMinutes(rnd.nextLong(3, 1440));
                String worker = workers[rnd.nextInt(workers.length)];
                String status;
                String error = null;
                long duration;
                if (i == 0) {
                    status = lastStatus;
                    if (!"SUCCESS".equals(status)) {
                        error = terminalError(task.getStatus());
                    }
                    duration = "TIMEOUT".equals(status)
                            ? rnd.nextLong(60_000, 63_000)
                            : rnd.nextLong(150, 2_500);
                } else {
                    int roll = rnd.nextInt(100);
                    if (roll < 12) {
                        status = "FAILED";
                        error = terminalError(task.getStatus());
                        duration = rnd.nextLong(150, 2_000);
                    } else if (roll < 16) {
                        status = "TIMEOUT";
                        error = "Claim older than TIMEOUT_SECONDS (60s) — requeued by leader (fix Y1)";
                        duration = rnd.nextLong(60_000, 63_000);
                    } else {
                        status = "SUCCESS";
                        duration = rnd.nextLong(200, 3_000);
                    }
                }
                String result = "JobName: [" + task.getTaskName() + "] is Run\n"
                        + "Simulated execution #" + i + " on " + worker + "\n"
                        + "JobName: [" + task.getTaskName() + "] is "
                        + ("SUCCESS".equals(status) ? "Done" : "ERROR: " + (error == null ? "unknown" : error));
                Map<String, Object> row = new HashMap<>();
                row.put("taskId", task.getId());
                row.put("workerId", worker);
                row.put("status", status);
                row.put("result", result);
                row.put("errorMessage", error);
                row.put("executedAt", executedAt);
                row.put("startedAt", executedAt.minusNanos(duration * 1_000_000L));
                row.put("finishedAt", executedAt);
                row.put("durationMs", duration);
                lastRunByTask.merge(task.getId(), executedAt,
                        (a, b) -> b.isAfter(a) ? b : a);
                rows.add(row);
            }
        }
        db.batch(sql, rows);
        // Backfill LAST_RUN_AT so cards show a real "Last failed/run" time.
        String updateLastRun = "UPDATE SYS_SCHEDULED_TASKS SET LAST_RUN_AT=:lastRunAt WHERE ID=:taskId";
        List<Map<String, Object>> lastRunRows = new ArrayList<>();
        for (Map.Entry<Long, LocalDateTime> e : lastRunByTask.entrySet()) {
            Map<String, Object> row = new HashMap<>();
            row.put("taskId", e.getKey());
            row.put("lastRunAt", e.getValue());
            lastRunRows.add(row);
        }
        db.batch(updateLastRun, lastRunRows);
    }

    private String terminalLogStatus(String taskStatus) {
        return switch (taskStatus == null ? "" : taskStatus) {
            case "ERROR", "DEAD" -> "FAILED";
            case "TIMEOUT" -> "TIMEOUT";
            default -> "SUCCESS";
        };
    }

    private String terminalError(String taskStatus) {
        return switch (taskStatus == null ? "" : taskStatus) {
            case "DEAD" -> "Retry budget exhausted (5/5) — task moved to DEAD letter queue (fix Y2)";
            case "TIMEOUT" -> "Claim older than TIMEOUT_SECONDS (60s) — requeued by leader (fix Y1)";
            case "ERROR" -> "Bean invocation failed: target scheduler job reported non-zero exit — xem log chi tiết trên worker";
            default -> "Simulated upstream timeout: upstream service did not respond within 2000ms";
        };
    }

    private void seedFakeWorkers() {
        LocalDateTime now = Times.nowUtc();
        String sql = """
                INSERT INTO SYS_SCHEDULER_WORKERS
                (WORKER_ID, OWNER_ID, OWNER_NAME, OWNER_EMAIL, MACHINE_NAME, HOSTNAME, PRIVATE_IP, PUBLIC_IP,
                 OS_NAME, OS_ARCH, JAVA_VERSION, APP_VERSION, ENVIRONMENT, LOCATION, STATUS,
                 CURRENT_TASK_ID, CURRENT_TASK_NAME, STARTED_AT, LAST_HEARTBEAT_AT, LAST_ERROR)
                VALUES (:workerId,:ownerId,:ownerName,:ownerEmail,:machineName,:hostname,:privateIp,:publicIp,
                        :osName,:osArch,:javaVersion,:appVersion,:environment,:location,:status,
                        :currentTaskId,:currentTaskName,:startedAt,:lastHeartbeatAt,:lastError)
                """;
        // The staging node from the reference console — fresh heartbeat, ONLINE.
        db.execute(sql, DataSet.params(
                "workerId", "devhub-batch-stag", "ownerId", "devhub", "ownerName", "DevHub Platform",
                "ownerEmail", "devops@devhub.local",
                "machineName", "devhub-batch-5b8bd786ct-c56vd", "hostname", "devhub-batch-5b8bd786ct-c56vd",
                "privateIp", "10.42.2.196", "publicIp", "14.225.222.97",
                "osName", "Linux", "osArch", "amd64", "javaVersion", "21.0.12.1",
                "appVersion", "devhub-batch-core-2.0.0", "environment", "staging", "location", "k3s-3",
                "status", "ONLINE", "currentTaskId", null, "currentTaskName", null,
                "startedAt", now.minusHours(30), "lastHeartbeatAt", now.minusSeconds(10),
                "lastError", null));

        db.execute(sql, DataSet.params(
                "workerId", "demo-worker-02", "ownerId", "devhub", "ownerName", "DevHub Batch",
                "ownerEmail", "devops@devhub.local",
                "machineName", "vn-hcm-batch-02", "hostname", "vn-hcm-batch-02",
                "privateIp", "10.20.1.16", "publicIp", "unknown",
                "osName", "Linux", "osArch", "amd64", "javaVersion", "21.0.13",
                "appVersion", "devhub-batch-core-2.0.0", "environment", "production", "location", "HCM DC-1",
                "status", "STALE", "currentTaskId", null, "currentTaskName", null,
                "startedAt", now.minusHours(4), "lastHeartbeatAt", now.minusHours(2),
                "lastError", null));

        db.execute(sql, DataSet.params(
                "workerId", "demo-worker-03", "ownerId", "devhub", "ownerName", "DevHub Batch",
                "ownerEmail", "devops@devhub.local",
                "machineName", "vn-hn-batch-03", "hostname", "vn-hn-batch-03",
                "privateIp", "10.30.8.21", "publicIp", "unknown",
                "osName", "Linux", "osArch", "amd64", "javaVersion", "21.0.13",
                "appVersion", "devhub-batch-core-1.9.0", "environment", "production", "location", "HN DC-2",
                "status", "OFFLINE", "currentTaskId", null, "currentTaskName", null,
                "startedAt", now.minusHours(50), "lastHeartbeatAt", now.minusHours(26),
                "lastError", "Decommissioned node (drained)"));

        db.execute(sql, DataSet.params(
                "workerId", "demo-worker-01", "ownerId", "devhub", "ownerName", "DevHub Batch",
                "ownerEmail", "devops@devhub.local",
                "machineName", "vn-hcm-batch-01", "hostname", "vn-hcm-batch-01",
                "privateIp", "10.20.1.15", "publicIp", "unknown",
                "osName", "Linux", "osArch", "amd64", "javaVersion", "21.0.13",
                "appVersion", "devhub-batch-core-2.0.0", "environment", "production", "location", "HCM DC-1",
                "status", "STALE", "currentTaskId", null, "currentTaskName", "ZZA0_1305_Price_Import_Daily",
                "startedAt", now.minusHours(5), "lastHeartbeatAt", now.minusHours(3),
                "lastError", "Worker lost connection mid-run — kept for forensic (claim released by Y1 recovery)"));
    }
}
