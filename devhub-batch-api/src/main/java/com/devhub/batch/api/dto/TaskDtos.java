package com.devhub.batch.api.dto;

import com.devhub.batch.api.service.JobTaxonomy;
import com.devhub.batch.core.model.ScheduledTask;

import java.time.LocalDateTime;
import java.util.List;

public final class TaskDtos {

    private TaskDtos() {}

    public record TaskDto(
            Long id, String functionCode, String functionName, String taskName, String beanClass,
            String scheduleType, String cronExpression, LocalDateTime scheduledTime,
            LocalDateTime startAt, LocalDateTime endAt, String timezone, String misfirePolicy,
            String status, Integer priority, String description, boolean requeueOnFailure,
            Integer timeoutSeconds, Integer attemptCount, Integer maxAttempt,
            String parameters,
            String lastTriggerId, String lastTriggerType, LocalDateTime lastTriggerAt,
            String lastTriggeredBy, String lastTriggerParams,
            String workerId, LocalDateTime claimedAt,
            LocalDateTime lastRunAt, LocalDateTime nextRunAt, LocalDateTime createdAt, LocalDateTime updatedAt,
            /** Job-board branch parsed from BEAN_CLASS by JobTaxonomy (single rule, server-side). */
            String jobSite, String jobSystem, String jobFunction,
            /** Health score (0..100, null = chưa có lần chạy) — điền bởi TaskQueryDao.page. */
            Integer healthScore, String healthLevel) {

        public static TaskDto fromModel(ScheduledTask t) {
            JobTaxonomy.JobBranch branch = JobTaxonomy.parse(t.getBeanClass());
            return fromModel(t, branch);
        }

        private static TaskDto fromModel(ScheduledTask t, JobTaxonomy.JobBranch branch) {
            return new TaskDto(t.getId(), t.getFunctionCode(), t.getFunctionName(), t.getTaskName(), t.getBeanClass(),
                    t.getScheduleType(), t.getCronExpression(), t.getScheduledTime(),
                    t.getStartAt(), t.getEndAt(), t.getTimezone(), t.getMisfirePolicy(),
                    t.getStatus(), t.getPriority(), t.getDescription(), t.isRequeueOnFailure(),
                    t.getTimeoutSeconds(), t.getAttemptCount(), t.getMaxAttempt(),
                    t.getParameters(),
                    t.getLastTriggerId(), t.getLastTriggerType(), t.getLastTriggerAt(),
                    t.getLastTriggeredBy(), t.getLastTriggerParams(),
                    t.getWorkerId(), t.getClaimedAt(),
                    t.getLastRunAt(), t.getNextRunAt(), t.getCreatedAt(), t.getUpdatedAt(),
                    branch.site(), branch.system(), branch.function(),
                    null, null);
        }

        /** Health stamp cho list rows (TaskQueryDao.page) — copy bất biến kèm điểm. */
        public TaskDto withHealth(Integer score, String level) {
            return new TaskDto(id, functionCode, functionName, taskName, beanClass,
                    scheduleType, cronExpression, scheduledTime,
                    startAt, endAt, timezone, misfirePolicy,
                    status, priority, description, requeueOnFailure,
                    timeoutSeconds, attemptCount, maxAttempt,
                    parameters,
                    lastTriggerId, lastTriggerType, lastTriggerAt,
                    lastTriggeredBy, lastTriggerParams,
                    workerId, claimedAt,
                    lastRunAt, nextRunAt, createdAt, updatedAt,
                    jobSite, jobSystem, jobFunction,
                    score, level);
        }

        // Row (Map<String,Object>) -> TaskDto mapping lives in
        // com.devhub.batch.api.dao.map.TaskRowMapper (MapStruct).
    }

    public record TaskPage(List<TaskDto> items, long total, int page, int size) {}

    public record TaskDetail(TaskDto task, List<MonitorDtos.LogDto> recentLogs) {}

    public record CreateTaskRequest(
            String functionCode, String functionName, String taskName, String beanClass,
            String scheduleType, String cronExpression, LocalDateTime scheduledTime,
            LocalDateTime startAt, LocalDateTime endAt, String timezone, String misfirePolicy,
            Integer priority, String description, Boolean requeueOnFailure, Integer timeoutSeconds,
            String parameters) {}

    public record UpdateTaskRequest(
            String functionCode, String functionName, String taskName, String beanClass,
            String scheduleType, String cronExpression, LocalDateTime scheduledTime,
            LocalDateTime startAt, LocalDateTime endAt, String timezone, String misfirePolicy,
            Integer priority, String description, Boolean requeueOnFailure, Integer timeoutSeconds,
            String parameters, Boolean resumeAfterSave) {}

    /** Body of POST /api/tasks/{id}/trigger — per-run parameter override (optional). */
    public record TriggerTaskRequest(String parameters) {}

    /**
     * Response of a successful run request. STATUS is REQUESTED: the scheduler
     * must still claim the task and a worker must run it — see runId on the
     * execution log / WebSocket events for the actual outcome.
     *
     * restoreStatus: for a one-shot test run of a PAUSED/ERROR/TIMEOUT/DEAD
     * task, the status the row returns to when the run finishes (null for
     * SCHEDULED tasks — the regular dispatch logic owns their next state).
     */
    public record TriggerResponse(
            String runId, Long taskId, String taskName, String status,
            LocalDateTime receivedAt, String restoreStatus, String message) {}
}
