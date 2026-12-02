package com.devhub.batch.api.demo;

import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.repository.JdbcTaskRepository.RepositoryException;
import com.devhub.batch.core.repository.TaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Bổ túc seed demo IDEMPOTENT cho DB demo đã có dữ liệu cũ.
 *
 * Vấn đề: {@link DemoSeeder} chỉ seed khi bảng task còn trống
 * ({@code event=demo.seed_skipped tasks=N}). DB demo dựng từ seed version cũ
 * còn giữ N task cũ → các job class thêm mới theo package
 * {@code com.devhub.batch.api.ZZ.A0.ZZA0_13xx/1401} được Danh mục Job quét
 * thấy nhưng KHÔNG có task tương ứng → Job Board trống nhánh.
 *
 * Giải pháp an toàn (không đụng dữ liệu đang chạy):
 *  - chạy SAU DemoSeeder (@Order(2)), chỉ trong profile demo;
 *  - so tên TASK_NAME với DB: có sẵn → GIỮ NGUYÊN (không đổi status, không
 *    đụng log/lịch); thiếu → THÊM MỚI ở trạng thái PAUSED để task xuất hiện
 *    trên Board mà scheduler KHÔNG tự chạy lịch;
 *  - chạy lại bao nhiêu lần cũng không nhân bản (unique TASK_NAME + check
 *    trước khi insert, thêm lưới chống UNIQUE_VIOLATION khi multi-worker);
 *  - không sinh log ảo cho task bổ túc — card hiển thị "chưa chạy" cho tới
 *    khi operator chạy thử bằng "Chạy ngay" (PAUSED restore đúng semantics).
 */
@Profile("demo")
@Component
@Order(2)
public class DemoTaskTopUp implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoTaskTopUp.class);

    private final TaskRepository repo;

    public DemoTaskTopUp(TaskRepository repo) {
        this.repo = repo;
    }

    @Override
    public void run(ApplicationArguments args) {
        Set<String> existing = new HashSet<>();
        for (ScheduledTask task : repo.findAll()) {
            existing.add(task.getTaskName());
        }

        List<ScheduledTask> definitions = DemoTaskCatalog.tasks();
        int added = 0;
        for (ScheduledTask definition : definitions) {
            if (existing.contains(definition.getTaskName())) {
                continue;
            }
            if (insertPaused(definition)) {
                added++;
            }
        }
        if (added > 0) {
            log.info("event=demo.topup existing={} added={} total_definitions={} note=missing_demo_tasks_added_paused",
                    existing.size(), added, definitions.size());
        } else {
            log.info("event=demo.topup existing={} added=0 nothing_to_do", existing.size());
        }
    }

    /** Insert bản sao ở trạng thái PAUSED; false khi bị tranh chấp UNIQUE (worker khác đã chèn). */
    private boolean insertPaused(ScheduledTask definition) {
        ScheduledTask task = new ScheduledTask();
        task.setTaskName(definition.getTaskName());
        task.setFunctionCode(definition.getFunctionCode());
        task.setFunctionName(definition.getFunctionName());
        task.setBeanClass(definition.getBeanClass());
        task.setScheduleType(definition.getScheduleType());
        task.setCronExpression(definition.getCronExpression());
        task.setScheduledTime(definition.getScheduledTime());
        task.setTimezone(definition.getTimezone());
        task.setMisfirePolicy(definition.getMisfirePolicy());
        task.setPriority(definition.getPriority());
        task.setDescription(definition.getDescription());
        task.setRequeueOnFailure(definition.isRequeueOnFailure());
        task.setTimeoutSeconds(definition.getTimeoutSeconds());
        task.setParameters(definition.getParameters());
        // Trạng thái PAUSED: xuất hiện trên Job Board, dispatch KHÔNG bao giờ
        // claim (chỉ SCHEDULED mới vào hàng chờ lịch).
        task.setStatus("PAUSED");
        try {
            repo.save(task);
            repo.updateStatus(task.getId(), "PAUSED");
            log.info("event=demo.topup_added taskName={} beanClass={} status=PAUSED",
                    task.getTaskName(), task.getBeanClass());
            return true;
        } catch (RepositoryException e) {
            String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (message.contains("unique") || message.contains("duplicate") || message.contains("uk_task_name")) {
                log.debug("event=demo.topup_skipped_unique taskName={}", task.getTaskName());
                return false;
            }
            throw e;
        }
    }
}
