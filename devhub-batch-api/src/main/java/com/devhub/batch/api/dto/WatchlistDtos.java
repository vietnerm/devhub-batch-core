package com.devhub.batch.api.dto;

import java.time.LocalDateTime;
import java.util.List;

public final class WatchlistDtos {

    private WatchlistDtos() {}

    /** One pinned row of SYS_USER_WATCHLIST (entityType TASK | WORKER). */
    public record WatchlistItem(
            Long id, String username, String entityType, String entityId, LocalDateTime createdAt) {}

    /** Body of POST /api/watchlist. */
    public record AddWatchRequest(String entityType, String entityId) {}

    /** Pinned task + health snapshot for the dashboard widget (last 10 terminal runs). */
    public record TaskWatch(
            Long id, String taskName, String status, String workerId,
            LocalDateTime lastRunAt, LocalDateTime nextRunAt,
            long runsWindow, long successWindow, double successRatePct, Long avgDurationMs) {}

    /** Pinned worker + heartbeat snapshot for the dashboard widget. */
    public record WorkerWatch(
            String workerId, String status, String machineName,
            LocalDateTime lastHeartbeatAt, Long currentTaskId, String currentTaskName) {}

    /**
     * GET /api/watchlist/detail — enriched watchlist for the dashboard widget.
     * missingTasks / missingWorkers carry pinned ids that no longer exist
     * (task deleted / worker deregistered): the UI reports them instead of
     * silently dropping the row.
     */
    public record WatchlistDetail(
            List<TaskWatch> tasks,
            List<WorkerWatch> workers,
            List<Long> missingTasks,
            List<String> missingWorkers,
            LocalDateTime generatedAt) {}
}
