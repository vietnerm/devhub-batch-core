package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.HealthScoreDao;
import com.devhub.batch.api.dto.HealthDtos.HealthFactors;
import com.devhub.batch.api.dto.HealthDtos.Suggestion;
import com.devhub.batch.api.dto.HealthDtos.ScoreLevel;
import com.devhub.batch.api.dto.HealthDtos.TaskHealth;
import com.devhub.batch.api.dto.HealthDtos.TerminalRun;
import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.repository.TaskRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Task Health Score ("Chẩn đoán trước khi hỏng") — MVP formula, deterministic
 * và documented để test được:
 *
 *   score = 80 * successRate + 20 * durationStability   (clamp 0..100)
 *
 *  - successRate  = SUCCESS / (số lần chạy terminal trong window 10 lần gần
 *    nhất; FAILED + TIMEOUT đều tính là không thành công).
 *  - durationStability = 1.0 khi chưa đủ dữ liệu so sánh; ngược lại so sánh
 *    trung bình duration của 3 lần GẦN NHẤT (theo recency của lần chạy; chỉ
 *    các duration hợp lệ trong nhóm được tính) với nền cũ (các lần từ thứ 4):
 *      ratio <= 1.2  → 1.0
 *      ratio  > 1.2  → max(0, 1 - (ratio - 1.2) / 1.8)   (ratio 3.0 → 0)
 *  - Chưa có lần chạy terminal nào → score null, level UNKNOWN (không bịa số).
 *
 * Level: HEALTHY >= 80, DEGRADED >= 50, CRITICAL < 50.
 * Suggestions là code máy đọc được + message tiếng Việt — UI map code sang
 * i18n khi cần, message giữ làm fallback hiển thị trực tiếp.
 */
@Service
public class HealthScoreService {

    public static final String LEVEL_HEALTHY = "HEALTHY";
    public static final String LEVEL_DEGRADED = "DEGRADED";
    public static final String LEVEL_CRITICAL = "CRITICAL";
    public static final String LEVEL_UNKNOWN = "UNKNOWN";

    public static final String SUG_STATUS_ERROR = "STATUS_ERROR";
    public static final String SUG_HIGH_FAILURE_RATE = "HIGH_FAILURE_RATE";
    public static final String SUG_DURATION_SLOWDOWN = "DURATION_SLOWDOWN";
    public static final String SUG_ALL_GOOD = "ALL_GOOD";

    private static final Set<String> ERROR_STATUSES = Set.of("ERROR", "TIMEOUT", "DEAD");
    private static final int RECENT_RUNS = 3;
    private static final double STABLE_RATIO = 1.2;
    private static final double STABILITY_DECAY = 1.8;

    private final TaskRepository repo;
    private final HealthScoreDao dao;

    public HealthScoreService(TaskRepository repo, HealthScoreDao dao) {
        this.repo = repo;
        this.dao = dao;
    }

    /** Full breakdown for GET /api/tasks/{id}/health. */
    public TaskHealth healthFor(Long taskId) {
        ScheduledTask task = repo.findById(taskId);
        if (task == null) {
            throw ApiException.notFound("Không tìm thấy task #" + taskId + " (task " + taskId + " does not exist)");
        }
        List<TerminalRun> runs = dao.terminalRuns(List.of(taskId)).getOrDefault(taskId, List.of());
        // Compute đúng một lần cho cả score, factors và suggestions — pure
        // function nên gọi 3 lần vẫn đúng kết quả, nhưng 1 lần là contract rõ.
        Computed c = compute(task.getStatus(), runs);
        return new TaskHealth(
                task.getId(), task.getTaskName(), task.getStatus(),
                c.score(), c.level(), LocalDateTime.now(),
                factors(c),
                suggestions(task.getStatus(), c));
    }

    /** Compact (score, level) per page row — used by TaskQueryDao to stamp TaskDto. */
    public ScoreLevel quickScore(String taskStatus, List<TerminalRun> runs) {
        Computed c = compute(taskStatus, runs);
        return new ScoreLevel(c.score(), c.level());
    }

    /* --- pure computation (unit-testable without any repository) ------------- */

    private record Computed(
            Integer score, String level,
            int runsWindow, double successRatePct, Long avgDurationMs,
            Long recentAvgDurationMs, Long olderAvgDurationMs,
            Integer durationSlowdownPct, LocalDateTime lastFailureAt) {}

    Computed compute(String taskStatus, List<TerminalRun> runs) {
        List<TerminalRun> safe = runs == null ? List.of() : runs;
        if (safe.isEmpty()) {
            return new Computed(null, LEVEL_UNKNOWN, 0, 0.0, null, null, null, null, null);
        }

        long success = safe.stream().filter(r -> "SUCCESS".equals(r.status())).count();
        double successRate = (double) success / safe.size();

        // Round 3 (PR #12 review): cohort "3 lần gần nhất" chia theo THỨ TỰ
        // CHẠY (recency) trước, rồi mới lọc duration thiếu/âm bên trong từng
        // nhóm — lọc trước khi chia nhóm làm một lần chạy lỗi duration "biến
        // mất" khỏi danh sách và kéo một lần chạy CŨ hơn vào nhóm recent,
        // lệch cả cohort lẫn điểm.
        List<TerminalRun> recentRuns = safe.subList(0, Math.min(RECENT_RUNS, safe.size()));
        List<TerminalRun> olderRuns = safe.size() > RECENT_RUNS
                ? safe.subList(RECENT_RUNS, safe.size())
                : List.of();
        Long avg = mean(durationsOf(safe));
        Long recent = mean(durationsOf(recentRuns));
        Long older = mean(durationsOf(olderRuns));

        double stability;
        Double ratio = null;
        if (recent == null || older == null || older <= 0) {
            stability = 1.0;
        } else {
            ratio = recent / (double) older;
            stability = ratio <= STABLE_RATIO
                    ? 1.0
                    : Math.max(0.0, 1.0 - (ratio - STABLE_RATIO) / STABILITY_DECAY);
        }

        int score = (int) Math.round(80 * successRate + 20 * stability);
        score = Math.max(0, Math.min(100, score));
        String level = score >= 80 ? LEVEL_HEALTHY : score >= 50 ? LEVEL_DEGRADED : LEVEL_CRITICAL;

        Integer slowdownPct = ratio == null ? null
                : ratio > STABLE_RATIO ? (int) Math.round((ratio - 1) * 100) : 0;
        LocalDateTime lastFailure = safe.stream()
                .filter(r -> !"SUCCESS".equals(r.status()))
                .map(TerminalRun::executedAt)
                .filter(java.util.Objects::nonNull)
                .max(LocalDateTime::compareTo)
                .orElse(null);

        return new Computed(score, level, safe.size(),
                Math.round(successRate * 1000.0) / 10.0, avg, recent, older, slowdownPct, lastFailure);
    }

    private HealthFactors factors(Computed c) {
        return new HealthFactors(c.runsWindow(), c.successRatePct(), c.avgDurationMs(),
                c.recentAvgDurationMs(), c.olderAvgDurationMs(), c.durationSlowdownPct(), c.lastFailureAt());
    }

    private List<Suggestion> suggestions(String taskStatus, Computed c) {
        List<Suggestion> out = new ArrayList<>();
        if (ERROR_STATUSES.contains(taskStatus)) {
            out.add(new Suggestion(SUG_STATUS_ERROR,
                    "Task đang ở trạng thái " + taskStatus + " — xử lý nguyên nhân rồi dùng "
                            + "“Kích hoạt lại lịch” để quay về SCHEDULED."));
        }
        if (c.runsWindow() >= 3 && c.successRatePct() < 50.0) {
            out.add(new Suggestion(SUG_HIGH_FAILURE_RATE,
                    "Tỷ lệ thất bại cao (" + c.successRatePct() + "% trong " + c.runsWindow()
                            + " lần gần nhất) — mở log các lần FAILED để tìm nguyên nhân."));
        }
        if (c.durationSlowdownPct() != null && c.durationSlowdownPct() > 30) {
            out.add(new Suggestion(SUG_DURATION_SLOWDOWN,
                    "Thời gian chạy tăng ~" + c.durationSlowdownPct() + "% so với nền cũ — "
                            + "kiểm tra hiệu năng worker hoặc ngưỡng timeout của task."));
        }
        if (out.isEmpty()) {
            out.add(new Suggestion(SUG_ALL_GOOD, "Các yếu tố sức khỏe đều trong ngưỡng bình thường."));
        }
        return out;
    }

    private static List<Long> durationsOf(List<TerminalRun> runs) {
        return runs.stream()
                .map(TerminalRun::durationMs)
                .filter(d -> d != null && d >= 0)
                .toList();
    }

    private static Long mean(List<Long> values) {
        if (values.isEmpty()) return null;
        double avg = values.stream().mapToLong(Long::longValue).average().orElse(0);
        return Math.round(avg);
    }
}
