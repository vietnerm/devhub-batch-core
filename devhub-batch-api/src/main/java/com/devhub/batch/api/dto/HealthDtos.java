package com.devhub.batch.api.dto;

import java.time.LocalDateTime;
import java.util.List;

public final class HealthDtos {

    private HealthDtos() {}

    /** One terminal run (SUCCESS/FAILED/TIMEOUT) — input of the health formula. */
    public record TerminalRun(String status, Long durationMs, LocalDateTime executedAt) {}

    /** Aggregated factors behind the score — shown in the breakdown panel. */
    public record HealthFactors(
            int runsWindow,
            double successRatePct,
            Long avgDurationMs,
            Long recentAvgDurationMs,
            Long olderAvgDurationMs,
            /** (recent/older - 1) * 100 when a baseline exists and it slowed down, otherwise 0; null when unknown. */
            Integer durationSlowdownPct,
            LocalDateTime lastFailureAt) {}

    /** Actionable hint derived from the factors (code is stable, message is Vietnamese). */
    public record Suggestion(String code, String message) {}

    /** Response of GET /api/tasks/{id}/health. score=null khi chưa có lần chạy nào. */
    public record TaskHealth(
            Long taskId, String taskName, String status,
            Integer score, String level, LocalDateTime computedAt,
            HealthFactors factors, List<Suggestion> suggestions) {}

    /** Compact (score, level) pair for list rows. */
    public record ScoreLevel(Integer score, String level) {}
}
