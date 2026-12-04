package com.devhub.batch.api.service;

import com.devhub.batch.api.dto.TaskDtos.TriggerResponse;
import com.devhub.batch.api.dto.TaskDtos.UpdateTaskRequest;
import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.model.TaskExecutionLog;
import com.devhub.batch.core.model.WorkerInfo;
import com.devhub.batch.core.repository.TaskRepository;
import com.devhub.batch.core.support.Times;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Edit lifecycle rules (Pause → Edit → Resume) and the run-request contract,
 * exercised against a hand-rolled in-memory repository stub.
 */
class TaskServiceTest {

    /** Minimal TaskRepository stub — only the transitions the service drives. */
    private static class StubRepo implements TaskRepository {
        final Map<Long, ScheduledTask> rows = new HashMap<>();
        long seq = 0;
        boolean nextRunReplanned;
        String triggerRunId;
        boolean reactivated;

        @Override public List<ScheduledTask> findAll() { return new ArrayList<>(rows.values()); }
        @Override public List<ScheduledTask> findByStatus(String status) { return new ArrayList<>(); }
        @Override public List<ScheduledTask> findRunningTasks() { return new ArrayList<>(); }
        @Override public ScheduledTask findById(Long id) { return rows.get(id); }

        @Override public ScheduledTask save(ScheduledTask task) {
            if (task.getId() == null) task.setId(++seq);
            rows.put(task.getId(), task);
            return task;
        }

        @Override public void updateStatus(Long taskId, String status) { rows.get(taskId).setStatus(status); }
        @Override public void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun, String status) { }
        @Override public void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun,
                                             String status, Integer attemptCount, String workerId, String claimToken) { }
        @Override public void updateNextRunAt(Long taskId, LocalDateTime nextRunAt) {
            ScheduledTask t = rows.get(taskId);
            if ("SCHEDULED".equals(t.getStatus())) t.setNextRunAt(nextRunAt);
        }
        @Override public void updatePlannedNextRun(Long taskId, LocalDateTime nextRunAtUtc) {
            ScheduledTask t = rows.get(taskId);
            if ("SCHEDULED".equals(t.getStatus()) || "PAUSED".equals(t.getStatus())) {
                t.setNextRunAt(nextRunAtUtc);
                nextRunReplanned = true;
            }
        }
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
                                                  String triggeredBy, String paramsSnapshot) {
            // Mirrors the SQL contract: one-shot statuses + no pending request.
            ScheduledTask t = rows.get(taskId);
            if (!("SCHEDULED".equals(t.getStatus()) || "PAUSED".equals(t.getStatus())
                    || "ERROR".equals(t.getStatus()) || "TIMEOUT".equals(t.getStatus())
                    || "DEAD".equals(t.getStatus()))) return false;
            if (t.getLastTriggerId() != null) return false;
            t.setLastTriggerId(runId);
            t.setLastTriggerType("MANUAL");
            t.setLastTriggerAt(triggerAtUtc);
            t.setLastTriggeredBy(triggeredBy);
            t.setLastTriggerParams(paramsSnapshot);
            if ("SCHEDULED".equals(t.getStatus())) t.setNextRunAt(triggerAtUtc);
            triggerRunId = runId;
            return true;
        }
        @Override public List<ScheduledTask> findDueTasks(LocalDateTime dueBefore, int limit) { return List.of(); }
        @Override public List<ScheduledTask> findOverdueUnclaimed(LocalDateTime before, int limit) { return List.of(); }
        @Override public List<ScheduledTask> findPendingManualRuns(int limit) { return List.of(); }
        @Override public void heartbeat(WorkerInfo worker, Long currentTaskId, String currentTaskName, String status, String error) { }
        @Override public void markWorkerOffline(String workerId) { }
        @Override public void markStaleWorkers(LocalDateTime heartbeatOlderThan) { }
    }

    private static ScheduledTask seeded(String status) {
        ScheduledTask t = new ScheduledTask();
        t.setTaskName("ZZA0_9000_Service_Test");
        t.setBeanClass("com.devhub.batch.core.support.NoopRunner");
        t.setScheduleType("RECURRING");
        t.setCronExpression("0 0 3 * * *");
        t.setTimezone("Asia/Ho_Chi_Minh");
        t.setStatus(status);
        t.setParameters("{\"batchSize\": 100, \"dbPassword\": \"super-secret\"}");
        return t;
    }

    private final StubRepo repo = new StubRepo();
    private final TaskService service = new TaskService(repo, null);

    private UpdateTaskRequest updateRequest(String cron) {
        return new UpdateTaskRequest(null, null, "ZZA0_9000_Service_Test", null, "RECURRING",
                cron, null, null, null, null, null, null, null, null, null, null, false);
    }

    @Test
    void scheduledTaskCannotBeEditedSilently() {
        repo.save(seeded("SCHEDULED"));
        ApiException e = assertThrows(ApiException.class, () -> service.update(1L, updateRequest("0 30 4 * * *"), false));
        assertEquals(409, e.getStatus());
        assertTrue(e.getMessage().contains("Tạm dừng"), "message must guide to pause first");
        assertFalse(repo.nextRunReplanned);
    }

    @Test
    void runningTaskIsLockedForEdit() {
        repo.save(seeded("RUNNING"));
        ApiException e = assertThrows(ApiException.class, () -> service.update(1L, updateRequest("0 30 4 * * *"), false));
        assertEquals(409, e.getStatus());
    }

    @Test
    void pausedEditKeepsPausedAndReplansNextRun() {
        repo.save(seeded("PAUSED"));
        ScheduledTask updated = service.update(1L, updateRequest("0 30 4 * * *"), false);
        assertEquals("PAUSED", updated.getStatus(), "save must NOT auto-resume");
        assertTrue(repo.nextRunReplanned, "schedule change must re-plan NEXT_RUN_AT while paused");
        assertEquals("0 30 4 * * *", updated.getCronExpression());
    }

    @Test
    void errorStateAllowsEditForInvestigation() {
        repo.save(seeded("ERROR"));
        ScheduledTask updated = service.update(1L, updateRequest("0 30 5 * * *"), false);
        assertEquals("ERROR", updated.getStatus());
    }

    @Test
    void pausedEditWithResumeFlagResumes() {
        repo.save(seeded("PAUSED"));
        ScheduledTask updated = service.update(1L, updateRequest("0 30 4 * * *"), true);
        assertEquals("SCHEDULED", updated.getStatus(), "explicit Save & resume must resume");
        assertNotNull(updated.getNextRunAt());
    }

    @Test
    void triggerReturnsRequestedWithRunIdAndMasksSecrets() {
        repo.save(seeded("SCHEDULED"));
        TriggerResponse response = service.triggerNow(1L, "{\"batchSize\": 250, \"dbPassword\": \"new-secret\"}", "admin");
        assertEquals("REQUESTED", response.status());
        assertNotNull(response.runId());
        assertTrue(response.runId().startsWith("R"));
        assertEquals("admin", repo.rows.get(1L).getLastTriggeredBy());
        String snapshot = repo.rows.get(1L).getLastTriggerParams();
        assertNotNull(snapshot);
        assertTrue(snapshot.contains("250"), "override must win the merge");
        assertTrue(snapshot.contains("***MASKED***"), "sensitive keys must be masked");
        assertFalse(snapshot.contains("super-secret"));
        assertFalse(snapshot.contains("new-secret"));
    }

    @Test
    void triggerRejectsRunningAndTerminalStatesWithExplanation() {
        repo.save(seeded("SCHEDULED"));
        repo.rows.get(1L).setStatus("RUNNING");
        ApiException running = assertThrows(ApiException.class, () -> service.triggerNow(1L, null, "admin"));
        assertEquals(409, running.getStatus());
        assertEquals("TASK_STATE_CONFLICT", running.getCode());
        assertTrue(running.getMessage().contains("chạy trùng"));

        repo.rows.get(1L).setStatus("STOPPED");
        ApiException stopped = assertThrows(ApiException.class, () -> service.triggerNow(1L, null, "admin"));
        assertEquals(409, stopped.getStatus());
        assertTrue(stopped.getMessage().contains("STOPPED"));
    }

    @Test
    void oneShotTriggerAcceptedForPausedAndFailedStatesWithRestoreStatus() {
        repo.save(seeded("SCHEDULED"));
        for (String status : List.of("PAUSED", "ERROR", "TIMEOUT", "DEAD")) {
            ScheduledTask row = repo.rows.get(1L);
            row.setStatus(status);
            row.setLastTriggerId(null);
            row.setLastTriggerType(null);
            TriggerResponse response = service.triggerNow(1L, null, "admin");
            assertEquals("REQUESTED", response.status(), status + " must accept a one-shot run");
            assertEquals(status, response.restoreStatus(), status + " must be restored after the run");
            assertEquals(status, repo.rows.get(1L).getStatus(), "request must not change the row status");
            assertTrue(response.message().contains("CHẠY THỬ"), "message must say one-shot test run");
        }
    }

    @Test
    void scheduledTriggerKeepsRestoreStatusNullAndBumpsPlan() {
        repo.save(seeded("SCHEDULED"));
        TriggerResponse response = service.triggerNow(1L, null, "admin");
        assertNull(response.restoreStatus());
        assertNotNull(repo.rows.get(1L).getNextRunAt());
    }

    @Test
    void pendingRequestBlocksSecondTriggerWithoutOverwrite() {
        repo.save(seeded("ERROR"));
        service.triggerNow(1L, null, "admin");
        String firstRunId = repo.triggerRunId;

        ApiException e = assertThrows(ApiException.class, () -> service.triggerNow(1L, null, "admin"));
        assertEquals(409, e.getStatus());
        assertEquals("RUN_REQUEST_PENDING", e.getCode());
        assertEquals(firstRunId, repo.rows.get(1L).getLastTriggerId(), "first request must survive");
    }

    @Test
    void reactivateBringsFailedTasksBackToSchedule() {
        repo.save(seeded("DEAD"));
        ScheduledTask reactivated = service.reactivate(1L);
        assertEquals("SCHEDULED", reactivated.getStatus());
        assertNotNull(reactivated.getNextRunAt(), "NEXT_RUN_AT must be re-planned on reactivate");
        assertTrue(repo.nextRunReplanned);
    }

    @Test
    void reactivateRejectsOtherStates() {
        repo.save(seeded("SCHEDULED"));
        ApiException scheduled = assertThrows(ApiException.class, () -> service.reactivate(1L));
        assertEquals(409, scheduled.getStatus());
        assertEquals("TASK_STATE_CONFLICT", scheduled.getCode());

        repo.save(seeded("PAUSED"));
        ApiException paused = assertThrows(ApiException.class, () -> service.reactivate(1L));
        assertEquals(409, paused.getStatus());
        assertTrue(paused.getMessage().contains("resume") || paused.getMessage().contains("Tiếp tục"));
    }

    @Test
    void parametersAreValidatedAndMaskedOnCreate() {
        var request = new com.devhub.batch.api.dto.TaskDtos.CreateTaskRequest(
                null, null, "ZZA0_9001_Create_Test", "com.devhub.batch.core.support.NoopRunner",
                "RECURRING", "0 0 3 * * *", null, null, null, "Asia/Ho_Chi_Minh", null,
                0, null, false, 3600,
                "{\"apiKey\": \"raw-secret\", \"batchSize\": 42}");
        ScheduledTask created = service.create(request);
        assertNotNull(created.getId());
        assertFalse(created.getParameters().contains("raw-secret"));
        assertTrue(created.getParameters().contains("***MASKED***"));
        assertTrue(created.getParameters().contains("42"));
    }

    @Test
    void invalidParametersJsonIsRejected() {
        var request = new com.devhub.batch.api.dto.TaskDtos.CreateTaskRequest(
                null, null, "ZZA0_9002_Bad_Params", "com.devhub.batch.core.support.NoopRunner",
                "RECURRING", "0 0 3 * * *", null, null, null, "Asia/Ho_Chi_Minh", null,
                0, null, false, 3600,
                "not-a-json-object");
        ApiException e = assertThrows(ApiException.class, () -> service.create(request));
        assertEquals(400, e.getStatus());
    }
}
