package com.devhub.batch.api.demo;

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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Job Board top-up: DB demo cũ (giữ nguyên N task cũ) được bổ các task còn
 * thiếu theo package mới ở trạng thái PAUSED, chạy lại không nhân bản.
 */
class DemoTaskTopUpTest {

    /** Stub repo chỉ hỗ trợ lưu/tìm — đủ cho luồng top-up. */
    private static class StubRepo implements TaskRepository {
        final Map<Long, ScheduledTask> rows = new HashMap<>();
        long seq = 0;
        final List<Long> statusUpdates = new ArrayList<>();

        @Override public List<ScheduledTask> findAll() { return new ArrayList<>(rows.values()); }
        @Override public List<ScheduledTask> findByStatus(String status) { return new ArrayList<>(); }
        @Override public List<ScheduledTask> findRunningTasks() { return new ArrayList<>(); }
        @Override public ScheduledTask findById(Long id) { return rows.get(id); }
        @Override public ScheduledTask save(ScheduledTask task) {
            if (task.getId() == null) task.setId(++seq);
            rows.put(task.getId(), task);
            return task;
        }
        @Override public void updateStatus(Long taskId, String status) {
            rows.get(taskId).setStatus(status);
            statusUpdates.add(taskId);
        }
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

    private static ScheduledTask oldTask(String name, String status) {
        ScheduledTask t = new ScheduledTask();
        t.setTaskName(name);
        t.setBeanClass("com.example.OldJob");
        t.setScheduleType("RECURRING");
        t.setCronExpression("0 0 1 * * *");
        t.setStatus(status);
        return t;
    }

    @Test
    void oldDatabase_keepsExistingTasks_addsMissingAsPaused() {
        StubRepo repo = new StubRepo();
        // "DB cũ": 12 task từ seed version cũ — tên demo + task lạ.
        List<String> oldNames = List.of(
                "DEMO_Welcome_Hello", "GOA4_0200_Daily_Document_Reminder",
                "ZZA0_1301_Catalog_Cleanup", "ZZA0_1302_Sched_Advocin_Daily", "ZZA0_1303_Catalog_BR_FullIndex",
                "ZZA0_1304_Catalog_Exec_FullLoad", "ZZA0_1305_Price_Import_Daily", "ZZA0_1306_Invoice_Exporter",
                "ZZA0_1307_Partner_Reconcile", "ZZA0_1308_Supplier_Feed_Dead", "ZZA0_1309_Document_Archive",
                "Legacy_Job_From_Old_Version");
        for (int i = 0; i < oldNames.size(); i++) {
            ScheduledTask t = oldTask(oldNames.get(i), i % 2 == 0 ? "SCHEDULED" : "COMPLETED");
            t.setId((long) (i + 1));
            repo.rows.put(t.getId(), t);
        }
        repo.seq = oldNames.size(); // stub: id mới tiếp sau task cũ, không đè
        int before = repo.rows.size();

        new DemoTaskTopUp(repo).run(null);

        // Chỉ các task MỚI THÊM bị gọi updateStatus — task cũ giữ nguyên status.
        long alreadyInCatalog = DemoTaskCatalog.tasks().stream()
                .filter(t -> oldNames.contains(t.getTaskName())).count();
        int addedExpected = DemoTaskCatalog.tasks().size() - (int) alreadyInCatalog;
        assertEquals(addedExpected, repo.statusUpdates.size());
        assertTrue(repo.statusUpdates.stream().allMatch(id -> id > before),
                "không được đụng trạng thái task cũ");
        assertEquals("COMPLETED", repo.findById(2L).getStatus(), "task cũ COMPLETED phải giữ nguyên");
        assertEquals("Legacy_Job_From_Old_Version", repo.findById(12L).getTaskName());

        int catalogSize = DemoTaskCatalog.tasks().size();
        assertEquals(before + addedExpected, repo.rows.size(),
                "chỉ thêm các task còn thiếu trong catalog (mỗi task đúng 1 lần)");

        // Mọi task mới thêm đều PAUSED.
        for (ScheduledTask t : repo.findAll()) {
            if (t.getId() > before) {
                assertEquals("PAUSED", t.getStatus(), () -> t.getTaskName() + " phải PAUSED");
                assertTrue(t.getBeanClass().startsWith("com.devhub.batch.api."));
            }
        }
    }

    @Test
    void idempotent_secondRunAddsNothing() {
        StubRepo repo = new StubRepo();
        DemoTaskTopUp topUp = new DemoTaskTopUp(repo);
        topUp.run(null);
        int afterFirst = repo.rows.size();
        assertEquals(DemoTaskCatalog.tasks().size(), afterFirst);

        topUp.run(null);
        assertEquals(afterFirst, repo.rows.size(), "chạy lại không được nhân bản task");
    }

    @Test
    void emptyDatabase_topUpAddsFullCatalogPaused() {
        StubRepo repo = new StubRepo();
        new DemoTaskTopUp(repo).run(null);
        assertEquals(DemoTaskCatalog.tasks().size(), repo.rows.size());
        for (ScheduledTask t : repo.findAll()) {
            assertEquals("PAUSED", t.getStatus());
        }
    }
}
