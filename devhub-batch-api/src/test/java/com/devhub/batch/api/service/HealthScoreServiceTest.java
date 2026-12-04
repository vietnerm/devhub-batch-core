package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.HealthScoreDao;
import com.devhub.batch.api.dto.HealthDtos.ScoreLevel;
import com.devhub.batch.api.dto.HealthDtos.Suggestion;
import com.devhub.batch.api.dto.HealthDtos.TaskHealth;
import com.devhub.batch.api.dto.HealthDtos.TerminalRun;
import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.model.TaskExecutionLog;
import com.devhub.batch.core.model.WorkerInfo;
import com.devhub.batch.core.repository.TaskRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Health Score formula + endpoint contract, chạy trên service thuần với
 * TaskRepository stub (không DB) — công thức phải deterministic:
 *
 *   score = clamp(0..100, 80 * successRate + 20 * durationStability)
 *   HEALTHY >= 80, DEGRADED >= 50, CRITICAL < 50, UNKNOWN khi không có run.
 */
class HealthScoreServiceTest {

    /** TaskRepository stub — chỉ findById được dùng (bề mặt interface đầy đủ). */
    private static class StubRepo implements TaskRepository {
        final Map<Long, ScheduledTask> rows = new HashMap<>();

        @Override public List<ScheduledTask> findAll() { return new ArrayList<>(rows.values()); }
        @Override public List<ScheduledTask> findByStatus(String status) { return List.of(); }
        @Override public List<ScheduledTask> findRunningTasks() { return List.of(); }
        @Override public ScheduledTask findById(Long id) { return rows.get(id); }
        @Override public ScheduledTask save(ScheduledTask task) {
            if (task.getId() == null) task.setId((long) (rows.size() + 1));
            rows.put(task.getId(), task);
            return task;
        }
        @Override public void updateStatus(Long taskId, String status) { }
        @Override public void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun, String status) { }
        @Override public void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun,
                                             String status, Integer attemptCount, String workerId, String claimToken) { }
        @Override public void updateNextRunAt(Long taskId, LocalDateTime nextRunAt) { }
        @Override public void updatePlannedNextRun(Long taskId, LocalDateTime nextRunAtUtc) { }
        @Override public void delete(Long taskId) { rows.remove(taskId); }
        @Override public String claimTask(Long taskId, String workerId, LocalDateTime staleClaimBefore) { return null; }
        @Override public void clearTaskClaim(Long taskId) { }
        @Override public boolean markTaskTimeout(Long taskId, String byWorkerId, String message, LocalDateTime requeueNextRun, String claimToken) { return false; }
        @Override public void saveLog(Long taskId, String status, String result, String error) { }
        @Override public void saveExecutionLog(Long taskId, String workerId, String status, String result, String error,
                                               LocalDateTime startedAt, LocalDateTime finishedAt, long durationMs) { }
        @Override public void saveExecutionLog(TaskExecutionLog log) { }
        @Override public List<TaskExecutionLog> findLogsByTaskId(Long taskId, int limit) { return List.of(); }
        @Override public void purgeLogsBefore(LocalDateTime before) { }
        @Override public boolean requestManualRun(Long taskId, String runId, LocalDateTime triggerAtUtc,
                                                  String triggeredBy, String paramsSnapshot) { return false; }
        @Override public List<ScheduledTask> findDueTasks(LocalDateTime dueBefore, int limit) { return List.of(); }
        @Override public List<ScheduledTask> findOverdueUnclaimed(LocalDateTime before, int limit) { return List.of(); }
        @Override public List<ScheduledTask> findPendingManualRuns(int limit) { return List.of(); }
        @Override public void heartbeat(WorkerInfo worker, Long currentTaskId, String currentTaskName, String status, String error) { }
        @Override public void markWorkerOffline(String workerId) { }
        @Override public void markStaleWorkers(LocalDateTime heartbeatOlderThan) { }
    }

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 1, 0, 0, 0);

    private static TerminalRun run(String status, Long durationMs, int minutesAgo) {
        return new TerminalRun(status, durationMs, T0.minusMinutes(minutesAgo));
    }

    private HealthScoreService service() {
        return new HealthScoreService(new StubRepo(), null); // dao chỉ dùng trong healthFor
    }

    /** Service với repo đã đăng ký task + dao trả về runs cố định. */
    private HealthScoreService withTask(ScheduledTask task, List<TerminalRun> runs) {
        StubRepo repo = new StubRepo();
        repo.rows.put(task.getId(), task);
        return new HealthScoreService(repo, new HealthScoreDao(null) {
            @Override
            public Map<Long, List<TerminalRun>> terminalRuns(List<Long> taskIds) {
                return Map.of(task.getId(), runs);
            }
        });
    }

    private static ScheduledTask task(long id, String name, String status) {
        ScheduledTask t = new ScheduledTask();
        t.setId(Long.valueOf(id));
        t.setTaskName(name);
        t.setStatus(status);
        return t;
    }

    @Test
    void chuaCoLanChayNao_scoreNull_levelUnknown() {
        ScoreLevel result = service().quickScore("SCHEDULED", List.of());
        assertNull(result.score());
        assertEquals("UNKNOWN", result.level());
    }

    @Test
    void toanThanhCong_durationOnDinh_score100_healthy() {
        List<TerminalRun> runs = new ArrayList<>();
        for (int i = 0; i < 10; i++) runs.add(run("SUCCESS", 1000L, i));
        ScoreLevel result = service().quickScore("SCHEDULED", runs);
        assertEquals(100, result.score());
        assertEquals("HEALTHY", result.level());
    }

    @Test
    void nuThatBai_durationOnDinh_score60_degraded() {
        // 5/10 SUCCESS, duration phẳng → 80*0.5 + 20*1 = 60
        List<TerminalRun> runs = new ArrayList<>();
        for (int i = 0; i < 5; i++) runs.add(run("SUCCESS", 1000L, i));
        for (int i = 5; i < 10; i++) runs.add(run("FAILED", 1000L, i));
        ScoreLevel result = service().quickScore("SCHEDULED", runs);
        assertEquals(60, result.score());
        assertEquals("DEGRADED", result.level());
    }

    @Test
    void durationTang3LanGanNhat_stabilityVe0_score80VanHealthy() {
        // nền cũ 1000ms, 3 lần gần nhất 3000ms → ratio 3.0 → stability 0
        // 100% success: 80 + 0 = 80 → đúng biên HEALTHY
        List<TerminalRun> runs = new ArrayList<>();
        runs.add(run("SUCCESS", 3000L, 0));
        runs.add(run("SUCCESS", 3000L, 10));
        runs.add(run("SUCCESS", 3000L, 20));
        for (int i = 3; i < 10; i++) runs.add(run("SUCCESS", 1000L, i * 10));
        ScoreLevel result = service().quickScore("SCHEDULED", runs);
        assertEquals(80, result.score());
        assertEquals("HEALTHY", result.level());
    }

    @Test
    void durationTangVuaVaFailNhieu_scoreCritical() {
        // 2/10 SUCCESS (80*0.2=16) + slowdown ratio 2.4 → stability 1-(1.2/1.8)≈0.333 (20*0.333≈6.67) → ≈23
        List<TerminalRun> runs = new ArrayList<>();
        runs.add(run("SUCCESS", 2400L, 0));
        runs.add(run("FAILED", 2400L, 1));
        runs.add(run("SUCCESS", 2400L, 2));
        for (int i = 3; i < 10; i++) runs.add(run("FAILED", 1000L, i));
        ScoreLevel result = service().quickScore("SCHEDULED", runs);
        assertEquals("CRITICAL", result.level());
        assertTrue(result.score() < 50, () -> "score=" + result.score());
    }

    @Test
    void statusErrorVaFailCao_coCacSuggestionTuongUng() {
        List<TerminalRun> runs = new ArrayList<>();
        for (int i = 0; i < 10; i++) runs.add(run("FAILED", 1000L, i));
        TaskHealth h = withTask(task(7L, "demo-flake", "ERROR"), runs).healthFor(7L);

        assertEquals("ERROR", h.status());
        assertEquals("demo-flake", h.taskName());
        assertEquals("CRITICAL", h.level());
        List<String> codes = h.suggestions().stream().map(Suggestion::code).toList();
        assertTrue(codes.contains(HealthScoreService.SUG_STATUS_ERROR));
        assertTrue(codes.contains(HealthScoreService.SUG_HIGH_FAILURE_RATE));
    }

    @Test
    void healthFor_taskKhongTonTai_bao404() {
        ApiException e = assertThrows(ApiException.class, () -> service().healthFor(999L));
        assertEquals(404, e.getStatus());
        assertTrue(e.getMessage().contains("999"));
    }

    @Test
    void slowdownTrenNgung_coSuggestionDurationSlowdownKemPhanTram() {
        List<TerminalRun> runs = new ArrayList<>();
        runs.add(run("SUCCESS", 4000L, 0));
        runs.add(run("SUCCESS", 4000L, 1));
        runs.add(run("SUCCESS", 4000L, 2));
        for (int i = 3; i < 10; i++) runs.add(run("SUCCESS", 1000L, i));

        TaskHealth h = withTask(task(3L, "slow-drift", "SCHEDULED"), runs).healthFor(3L);
        Suggestion slowdown = h.suggestions().stream()
                .filter(s -> HealthScoreService.SUG_DURATION_SLOWDOWN.equals(s.code()))
                .findFirst().orElseThrow();
        assertTrue(slowdown.message().contains("300%"), () -> slowdown.message());
        assertEquals(300, h.factors().durationSlowdownPct());
    }

    @Test
    void moiThuOnDinh_allGood_vaFactorKhongSlowdown() {
        List<TerminalRun> runs = new ArrayList<>();
        for (int i = 0; i < 10; i++) runs.add(run("SUCCESS", 1000L, i));

        TaskHealth h = withTask(task(4L, "steady", "SCHEDULED"), runs).healthFor(4L);
        assertEquals("HEALTHY", h.level());
        assertEquals(100, h.score());
        assertEquals(1, h.suggestions().size());
        assertEquals(HealthScoreService.SUG_ALL_GOOD, h.suggestions().get(0).code());
        assertEquals(0, h.factors().durationSlowdownPct());
    }

    @Test
    void lanLoiGanNhat_duocBaoTrongFactors() {
        List<TerminalRun> runs = new ArrayList<>();
        runs.add(run("SUCCESS", 1000L, 5));
        runs.add(run("FAILED", 1000L, 30)); // newest failure
        runs.add(run("SUCCESS", 1000L, 60));

        TaskHealth h = withTask(task(5L, "flaky", "SCHEDULED"), runs).healthFor(5L);
        assertEquals(T0.minusMinutes(30), h.factors().lastFailureAt());
    }

    @Test
    void durationThieuKhongDuocKeoRunCuVaoNhom3LanGanNhat() {
        // Round 3 (manus): cohort "3 lần gần nhất" chia theo recency của LẦN
        // CHẠY, không phải theo mảng duration đã lọc — nếu lọc trước, run thiếu
        // duration "biến mất" và kéo run cũ hơn vào nhóm recent, lệch cả cohort
        // lẫn điểm.
        // newest→cũ: 3000, null, 3000 | nền cũ 1000×7.
        List<TerminalRun> runs = new ArrayList<>();
        runs.add(run("SUCCESS", 3000L, 0));
        runs.add(run("SUCCESS", null, 1)); // thiếu duration — vẫn chiếm chỗ trong cohort
        runs.add(run("SUCCESS", 3000L, 2));
        for (int i = 3; i < 10; i++) runs.add(run("SUCCESS", 1000L, i));

        TaskHealth h = withTask(task(8L, "null-gap", "SCHEDULED"), runs).healthFor(8L);
        // recent = mean(3000, 3000) = 3000; older = 1000 → ratio 3.0 → stability 0.
        assertEquals(80, h.score(), () -> "score=" + h.score() + " factors=" + h.factors());
        assertEquals(3000L, h.factors().recentAvgDurationMs());
        assertEquals(200, h.factors().durationSlowdownPct(), "ratio 3.0 → +200%");
        // Bị lệch cohort (lọc trước) thì recent sẽ = 2333, slowdown ~133% — khác
        // rõ ràng với kỳ vọng trên.
    }

    @Test
    void durationAm_biloicKhoiTrungBinhKhongLechCohort() {
        // Round 3: duration âm (dữ liệu hỏng) bị loại khỏi trung bình nhưng
        // vẫn chiếm chỗ trong cohort theo recency — không kéo run cũ vào nhóm.
        List<TerminalRun> runs = new ArrayList<>();
        runs.add(run("SUCCESS", 1000L, 0));
        runs.add(run("SUCCESS", -5L, 1)); // hỏng
        runs.add(run("SUCCESS", 1000L, 2));
        for (int i = 3; i < 10; i++) runs.add(run("SUCCESS", 1000L, i));

        TaskHealth h = withTask(task(9L, "negative-duration", "SCHEDULED"), runs).healthFor(9L);
        assertEquals(100, h.score(), () -> "score=" + h.score() + " factors=" + h.factors());
        assertEquals(1000L, h.factors().recentAvgDurationMs());
        assertEquals(1000L, h.factors().avgDurationMs());
        assertEquals(0, h.factors().durationSlowdownPct());
    }
}
