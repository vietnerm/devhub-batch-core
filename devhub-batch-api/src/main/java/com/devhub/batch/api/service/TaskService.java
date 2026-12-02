package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.LogQueryDao;
import com.devhub.batch.api.dto.MonitorDtos.LogDto;
import com.devhub.batch.api.dto.TaskDtos.CreateTaskRequest;
import com.devhub.batch.api.dto.TaskDtos.TaskDetail;
import com.devhub.batch.api.dto.TaskDtos.TaskDto;
import com.devhub.batch.api.dto.TaskDtos.TriggerResponse;
import com.devhub.batch.api.dto.TaskDtos.UpdateTaskRequest;
import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.repository.JdbcTaskRepository.RepositoryException;
import com.devhub.batch.core.repository.TaskRepository;
import com.devhub.batch.core.schedule.SchedulePlanner;
import org.springframework.stereotype.Service;

import com.devhub.batch.core.support.Times;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * All writes flow through the core {@link TaskRepository}: schedule validation,
 * NEXT_RUN_AT planning (Y5) and status transitions stay owned by the engine.
 * The API never issues its own UPDATE against SYS_SCHEDULED_TASKS.
 *
 * Edit lifecycle (Pause → Edit → Resume):
 *  - RUNNING  → locked (409): wait for the run to finish, then pause.
 *  - SCHEDULED → pause first (409 with guidance): an edit must never silently
 *    change the schedule of a task the scheduler is dispatching from.
 *  - PAUSED → editable; the row stays PAUSED after save (no auto-resume).
 *  - ERROR / TIMEOUT / DEAD → editable (they are not scheduled, nothing can
 *    "silently" change); the fix usually requires editing before resume/pause.
 *
 * A schedule change re-plans NEXT_RUN_AT immediately (SCHEDULED and PAUSED via
 * TaskRepository.updatePlannedNextRun), so resume never resurrects a stale
 * next-run instant from the old cron/timezone.
 */
@Service
public class TaskService {

    private static final DateTimeFormatter RUN_ID_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /**
     * Statuses a manual run request may target. SCHEDULED bumps NEXT_RUN_AT
     * (regular dispatch); PAUSED/ERROR/TIMEOUT/DEAD get a one-shot test run
     * that restores the pre-run status afterwards. RUNNING can never be
     * double-run and STOPPED/COMPLETED are terminal by design.
     */
    static final java.util.Set<String> RUNNABLE_STATUSES =
            java.util.Set.of("SCHEDULED", "PAUSED", "ERROR", "TIMEOUT", "DEAD");

    private final TaskRepository repo;
    private final LogQueryDao logs;

    public TaskService(TaskRepository repo, LogQueryDao logs) {
        this.repo = repo;
        this.logs = logs;
    }

    public TaskDetail detail(Long id) {
        ScheduledTask task = require(id);
        return new TaskDetail(TaskDto.fromModel(task), logs.findByTask(id, 20));
    }

    public ScheduledTask create(CreateTaskRequest r) {
        ScheduledTask task = new ScheduledTask();
        task.setFunctionCode(r.functionCode());
        task.setFunctionName(r.functionName());
        task.setTaskName(required(r.taskName(), "taskName is required (TASK_NAME)"));
        task.setBeanClass(required(r.beanClass(), "beanClass is required (BEAN_CLASS)"));
        task.setScheduleType(r.scheduleType());
        task.setCronExpression(r.cronExpression());
        task.setScheduledTime(r.scheduledTime());
        task.setStartAt(r.startAt());
        task.setEndAt(r.endAt());
        task.setTimezone(r.timezone());
        task.setMisfirePolicy(r.misfirePolicy());
        task.setPriority(r.priority());
        task.setDescription(r.description());
        task.setRequeueOnFailure(Boolean.TRUE.equals(r.requeueOnFailure()));
        task.setTimeoutSeconds(r.timeoutSeconds());
        // Parameter defaults are validated and secret-masked before persistence.
        task.setParameters(safeParams(r.parameters()));
        task.setStatus("SCHEDULED");
        try {
            return repo.save(task);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.badRequest(invalid.getMessage());
        }
    }

    public ScheduledTask update(Long id, UpdateTaskRequest r, boolean resumeAfterSave) {
        ScheduledTask task = require(id);
        String status = task.getStatus();
        if ("RUNNING".equals(status)) {
            throw ApiException.conflict("Không thể sửa task đang chạy — đợi lần chạy kết thúc (hoặc timeout) rồi tạm dừng/sửa. "
                    + "(task is RUNNING — pause or wait first)");
        }
        if ("SCHEDULED".equals(status)) {
            throw ApiException.conflict("Task đang ở trạng thái Đã lên lịch — phải Tạm dừng trước khi sửa để tránh thay đổi "
                    + "âm thầm lịch đang chạy. (pause before edit)");
        }
        boolean editable = "PAUSED".equals(status) || "ERROR".equals(status)
                || "TIMEOUT".equals(status) || "DEAD".equals(status);
        if (!editable) {
            throw ApiException.conflict("Trạng thái " + status + " không cho phép sửa (not editable in status " + status + ")");
        }

        if (r.functionCode() != null) task.setFunctionCode(r.functionCode());
        if (r.functionName() != null) task.setFunctionName(r.functionName());
        if (r.taskName() != null) task.setTaskName(required(r.taskName(), "taskName must not be blank"));
        if (r.beanClass() != null) task.setBeanClass(required(r.beanClass(), "beanClass must not be blank"));
        if (r.scheduleType() != null) task.setScheduleType(r.scheduleType());
        if (r.cronExpression() != null) task.setCronExpression(r.cronExpression());
        if (r.scheduledTime() != null) task.setScheduledTime(r.scheduledTime());
        if (r.startAt() != null) task.setStartAt(r.startAt());
        if (r.endAt() != null) task.setEndAt(r.endAt());
        if (r.timezone() != null) task.setTimezone(r.timezone());
        if (r.misfirePolicy() != null) task.setMisfirePolicy(r.misfirePolicy());
        if (r.priority() != null) task.setPriority(r.priority());
        if (r.description() != null) task.setDescription(r.description());
        if (r.requeueOnFailure() != null) task.setRequeueOnFailure(r.requeueOnFailure());
        if (r.timeoutSeconds() != null) task.setTimeoutSeconds(r.timeoutSeconds());
        if (r.parameters() != null) task.setParameters(safeParams(r.parameters()));
        try {
            // Status is intentionally NOT part of the request: a save keeps the
            // task PAUSED (or in its ERROR/TIMEOUT/DEAD state) — only an explicit
            // resume moves it back to SCHEDULED.
            repo.save(task);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.badRequest(invalid.getMessage());
        }
        // A schedule change invalidates the stored NEXT_RUN_AT — re-plan it for
        // SCHEDULED and PAUSED rows so resume never uses the old cron's slot.
        if ("SCHEDULED".equals(task.getStatus()) || "PAUSED".equals(task.getStatus())) {
            repo.updatePlannedNextRun(id, SchedulePlanner.initialNextRun(task, Times.nowUtc()));
        }
        if (resumeAfterSave && "PAUSED".equals(task.getStatus())) {
            return resume(id);
        }
        return require(id);
    }

    public ScheduledTask pause(Long id) {
        ScheduledTask task = require(id);
        if (!"SCHEDULED".equals(task.getStatus())) {
            throw ApiException.conflict("Chỉ pause được task ở trạng thái SCHEDULED (current: " + task.getStatus() + ")");
        }
        repo.updateStatus(id, "PAUSED");
        return require(id);
    }

    public ScheduledTask resume(Long id) {
        ScheduledTask task = require(id);
        if (!"PAUSED".equals(task.getStatus())) {
            throw ApiException.conflict("Chỉ resume được task ở trạng thái PAUSED (current: " + task.getStatus() + ")");
        }
        repo.updateStatus(id, "SCHEDULED");
        ScheduledTask reloaded = require(id);
        if (reloaded.getNextRunAt() == null || reloaded.getNextRunAt().isBefore(Times.nowUtc())) {
            repo.updateNextRunAt(id, SchedulePlanner.initialNextRun(reloaded, Times.nowUtc()));
        }
        return require(id);
    }

    /**
     * Run-now request. STATUS of the response is REQUESTED — the scheduler must
     * still claim the task and a worker must run it. The returned runId travels
     * with the execution log (RUN_ID) and WebSocket events so the UI can follow
     * exactly this run even when several triggers happen back to back.
     *
     * One-shot semantics (restoreStatus): for PAUSED/ERROR/TIMEOUT/DEAD the run
     * is a TEST — the row returns to restoreStatus when it finishes, the
     * recurring schedule is never silently re-enabled (explicit resume /
     * reactivate only).
     */
    public TriggerResponse triggerNow(Long id, String parametersOverride, String requestedBy) {
        ScheduledTask task = require(id);
        String status = task.getStatus() == null ? "" : task.getStatus();
        if (!RUNNABLE_STATUSES.contains(status)) {
            throw ApiException.conflict(switch (status) {
                case "RUNNING" -> "Task đang chạy — không thể chạy trùng. Đợi lần chạy hiện tại kết thúc "
                        + "(hoặc timeout) rồi hãy gửi yêu cầu mới. (RUNNING)";
                case "STOPPED" -> "Task đã dừng hẳn (STOPPED) — không thể chạy ngay. Nếu cần chạy lại, "
                        + "kiểm tra cấu hình rồi kích hoạt lại lịch. (STOPPED)";
                case "COMPLETED" -> "Task đã hoàn thành (COMPLETED) — lịch một lần đã chạy xong. "
                        + "Cần chạy lại thì sửa lịch hoặc tạo task mới. (COMPLETED)";
                default -> "Trạng thái " + status + " không cho phép gửi yêu cầu chạy "
                        + "(only SCHEDULED/PAUSED/ERROR/TIMEOUT/DEAD accept run requests)";
            }, "TASK_STATE_CONFLICT");
        }
        if (task.getLastTriggerId() != null) {
            // A pending/active manual request already rides this row — never overwrite it.
            throw ApiException.conflict("Đã có yêu cầu chạy đang chờ hoặc đang thực hiện cho task này "
                    + "(runId " + task.getLastTriggerId() + ", gửi lúc " + task.getLastTriggerAt()
                    + "). Đợi lần chạy đó kết thúc rồi gửi yêu cầu mới — yêu cầu mới sẽ không ghi đè yêu cầu cũ.",
                    "RUN_REQUEST_PENDING");
        }
        String effective;
        try {
            effective = safeParams(TaskParams.merge(task.getParameters(), parametersOverride));
        } catch (IllegalArgumentException invalid) {
            throw ApiException.badRequest(invalid.getMessage());
        }
        String runId = newRunId();
        LocalDateTime now = Times.nowUtc();
        boolean accepted = repo.requestManualRun(id, runId, now, requestedBy, effective);
        if (!accepted) {
            // Lost a race: the task was just claimed by a worker, just changed
            // state, or another request landed first — report honestly.
            throw ApiException.conflict("Yêu cầu chưa được tiếp nhận: task vừa chuyển trạng thái hoặc có yêu cầu "
                    + "khác được ghi trước. Vui lòng tải lại dữ liệu mới nhất rồi thử lại.",
                    "TASK_STATE_CONFLICT");
        }
        String restoreStatus = "SCHEDULED".equals(status) ? null : status;
        String message = "SCHEDULED".equals(status)
                ? "Đã nhận yêu cầu chạy — đang chờ scheduler tiếp nhận (poll " + runId + ")"
                : "Đã nhận yêu cầu CHẠY THỬ MỘT LẦN (runId " + runId + ") — task sẽ quay về trạng thái "
                  + status + " sau khi chạy xong; lịch định kỳ không được bật lại tự động.";
        return new TriggerResponse(runId, task.getId(), task.getTaskName(), "REQUESTED", now, restoreStatus, message);
    }

    /**
     * Explicit path back to the schedule for failed states: ERROR/TIMEOUT/DEAD
     * → SCHEDULED with a freshly planned NEXT_RUN_AT. Never called implicitly —
     * the UI exposes it as a separate action from the one-shot test run, and
     * operators are expected to fix the task (edit) before reactivating.
     */
    public ScheduledTask reactivate(Long id) {
        ScheduledTask task = require(id);
        String status = task.getStatus() == null ? "" : task.getStatus();
        if ("RUNNING".equals(status)) {
            throw ApiException.conflict("Task đang chạy — đợi lần chạy kết thúc rồi mới kích hoạt lại lịch. (RUNNING)",
                    "TASK_STATE_CONFLICT");
        }
        if (!"ERROR".equals(status) && !"TIMEOUT".equals(status) && !"DEAD".equals(status)) {
            throw ApiException.conflict("Chỉ kích hoạt lại được task ở trạng thái LỖI/QUÁ HẠN/DEAD — task hiện "
                    + status + ". PAUSED dùng Tiếp tục lịch (resume), SCHEDULED không cần kích hoạt lại.",
                    "TASK_STATE_CONFLICT");
        }
        repo.updateStatus(id, "SCHEDULED");
        ScheduledTask reloaded = require(id);
        repo.updatePlannedNextRun(id, SchedulePlanner.initialNextRun(reloaded, Times.nowUtc()));
        return require(id);
    }

    /** UTC "now" for the run-request stamp comes from the core clock. */
    public LogDto logByRunId(Long taskId, String runId) {
        return logs.findByRunId(taskId, runId);
    }

    /** Parameter contract violations surface as HTTP 400 with the field name. */
    private static String safeParams(String raw) {
        try {
            return TaskParams.mask(TaskParams.normalize(raw, "parameters"));
        } catch (IllegalArgumentException invalid) {
            throw ApiException.badRequest(invalid.getMessage());
        }
    }

    private String newRunId() {
        // Wall-clock prefix (readable in the DB) + 12 hex chars of UUID —
        // hex-only, fits VARCHAR(64), no JDK Base64 (CVE-2026-114938 policy).
        return "R" + RUN_ID_FMT.format(Times.nowUtc()) + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    public void delete(Long id) {
        ScheduledTask task = require(id);
        if ("RUNNING".equals(task.getStatus())) {
            throw ApiException.conflict("Không thể xóa task đang chạy (wait for it to finish or timeout)");
        }
        try {
            repo.delete(id);
        } catch (RepositoryException e) {
            throw new ApiException(500, e.getMessage());
        }
    }

    private ScheduledTask require(Long id) {
        ScheduledTask task = repo.findById(id);
        if (task == null) throw ApiException.notFound("Không tìm thấy task #" + id);
        return task;
    }

    private static String required(String value, String message) {
        if (value == null || value.isBlank()) throw ApiException.badRequest(message);
        return value.trim();
    }
}
