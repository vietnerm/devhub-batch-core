package com.devhub.batch.api.demo;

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
import com.devhub.batch.api.demo.DemoHelloJob;
import com.devhub.batch.core.model.ScheduledTask;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Định nghĩa dùng chung cho bộ task demo (15 task) — dùng bởi:
 *
 *  - {@link DemoSeeder}: seed đầy đủ khi bảng task còn TRỐNG (DB demo mới,
 *    kèm ~600 log + 4 worker mẫu, đủ trạng thái cho board sinh động);
 *  - {@link DemoTaskTopUp}: seed BỔ TÚC idempotent cho DB demo cũ còn giữ
 *    task từ seed version cũ — thêm thiếu, giữ nguyên phần đang có, task mới
 *    luôn ở trạng thái PAUSED (không tự chạy lịch).
 *
 * Mọi task trỏ vào job class theo quy ước package production
 * com.devhub.batch.api.<SITE>.<SYSTEM>.<FUNCTION>.* — JobTaxonomy suy nhánh
 * site/system từ package để dựng cây Job Board.
 */
final class DemoTaskCatalog {

    private DemoTaskCatalog() {}

    /** Danh sách định nghĩa mới mỗi lần gọi (không dùng chung instance). */
    static List<ScheduledTask> tasks() {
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

        return tasks;
    }

    private static ScheduledTask recurring(String taskName, String functionCode, String functionName,
                                           Class<?> beanClass, String cron, String misfire, int priority,
                                           String description, boolean requeue, String status) {
        return recurring(taskName, functionCode, functionName, beanClass, cron, misfire, priority,
                description, requeue, status, null);
    }

    private static ScheduledTask recurring(String taskName, String functionCode, String functionName,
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

    private static ScheduledTask once(String taskName, String functionCode, String functionName,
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
}
