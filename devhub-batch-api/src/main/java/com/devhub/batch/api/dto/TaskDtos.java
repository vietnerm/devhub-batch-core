package com.devhub.batch.api.dto;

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
            Integer timeoutSeconds, String workerId, LocalDateTime claimedAt,
            LocalDateTime lastRunAt, LocalDateTime nextRunAt, LocalDateTime createdAt, LocalDateTime updatedAt) {

        public static TaskDto fromModel(ScheduledTask t) {
            return new TaskDto(t.getId(), t.getFunctionCode(), t.getFunctionName(), t.getTaskName(), t.getBeanClass(),
                    t.getScheduleType(), t.getCronExpression(), t.getScheduledTime(),
                    t.getStartAt(), t.getEndAt(), t.getTimezone(), t.getMisfirePolicy(),
                    t.getStatus(), t.getPriority(), t.getDescription(), t.isRequeueOnFailure(),
                    t.getTimeoutSeconds(), t.getWorkerId(), t.getClaimedAt(),
                    t.getLastRunAt(), t.getNextRunAt(), t.getCreatedAt(), t.getUpdatedAt());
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
            Integer priority, String description, Boolean requeueOnFailure, Integer timeoutSeconds) {}

    public record UpdateTaskRequest(
            String functionCode, String functionName, String taskName, String beanClass,
            String scheduleType, String cronExpression, LocalDateTime scheduledTime,
            LocalDateTime startAt, LocalDateTime endAt, String timezone, String misfirePolicy,
            Integer priority, String description, Boolean requeueOnFailure, Integer timeoutSeconds) {}
}
