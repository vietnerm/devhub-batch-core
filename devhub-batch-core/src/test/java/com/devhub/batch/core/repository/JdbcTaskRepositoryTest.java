package com.devhub.batch.core.repository;

import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.model.WorkerInfo;
import com.devhub.batch.core.schedule.ScheduleValidator;
import com.devhub.batch.core.support.H2Support;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import vn.io.devhub.flowsql.DataSet;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdbcTaskRepositoryTest {

    private final H2Support h2 = H2Support.create();

    @AfterEach
    void tearDown() {
        h2.close();
    }

    private ScheduledTask recurringTask(String name) {
        ScheduledTask t = new ScheduledTask();
        t.setTaskName(name);
        t.setBeanClass("com.devhub.batch.core.support.NoopRunner");
        t.setScheduleType(ScheduleValidator.RECURRING);
        t.setCronExpression("0 */2 * * * *");
        t.setStatus("SCHEDULED");
        t.setDescription("integration test task");
        return t;
    }

    private ScheduledTask onceTask(String name) {
        ScheduledTask t = new ScheduledTask();
        t.setTaskName(name);
        t.setBeanClass("com.devhub.batch.core.support.NoopRunner");
        t.setScheduleType(ScheduleValidator.ONCE);
        t.setScheduledTime(LocalDateTime.now().plusSeconds(3600));
        t.setStatus("SCHEDULED");
        t.setDescription("one-shot");
        return t;
    }

    @Test
    void saveComputesInitialNextRun() {
        ScheduledTask saved = h2.repo().save(recurringTask("t-next"));
        assertNotNull(saved.getId());
        assertNotNull(saved.getNextRunAt());
        assertTrue(saved.getNextRunAt().isAfter(LocalDateTime.now().minusSeconds(5)));
    }

    @Test
    void invalidScheduleIsRejected() {
        ScheduledTask bad = recurringTask("t-bad");
        bad.setCronExpression("0 0 25 * * *");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> h2.repo().save(bad));
    }

    /**
     * The claim is the most race-sensitive statement of the whole scheduler:
     * N concurrent workers, exactly one winner per due task.
     */
    @Test
    void claimIsAtomicUnderConcurrency() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int round = 0; round < 25; round++) {
                ScheduledTask saved = h2.repo().save(recurringTask("t-claim-" + round));
                long id = saved.getId();
                AtomicInteger winners = new AtomicInteger();
                CountDownLatch ready = new CountDownLatch(4);
                List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    final String worker = "w" + i;
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        try { ready.await(); } catch (InterruptedException ignored) { }
                        if (h2.repo().claimTask(id, worker, LocalDateTime.now().plusSeconds(3600)) != null) {
                            winners.incrementAndGet();
                        }
                    }));
                }
                for (java.util.concurrent.Future<?> f : futures) f.get(10, TimeUnit.SECONDS);
                assertEquals(1, winners.get(), "round " + round + ": exactly one claimer must win");
                assertEquals("RUNNING", h2.queryString("SELECT STATUS FROM SYS_SCHEDULED_TASKS WHERE ID=" + id));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void claimFailsWhileFreshlyClaimed() {
        ScheduledTask saved = h2.repo().save(onceTask("t-fresh"));
        long id = saved.getId();
        String firstClaim = h2.repo().claimTask(id, "w1", LocalDateTime.now().plusSeconds(3600));
        assertNotNull(firstClaim, "claim thắng phải trả về token");
        assertNull(h2.repo().claimTask(id, "w2", LocalDateTime.now().plusSeconds(3600)));
    }

    @Test
    void claimReplacesStaleClaim() {
        ScheduledTask saved = h2.repo().save(onceTask("t-stale"));
        long id = saved.getId();
        String staleToken = h2.repo().claimTask(id, "dead-worker", LocalDateTime.now().plusSeconds(3600));
        assertNotNull(staleToken);
        // Crash of dead-worker: claim is 2 hours old, timeout is 1 hour.
        // Recovery/requeue puts the task back to SCHEDULED keeping the old claim,
        // exactly like markTaskTimeout(..., requeueNextRun) does.
        h2.update("UPDATE SYS_SCHEDULED_TASKS SET CLAIMED_AT = :claimedAt, STATUS = 'SCHEDULED' WHERE ID = :id",
                DataSet.params("claimedAt", LocalDateTime.now().minusHours(2), "id", id));
        String freshToken = h2.repo().claimTask(id, "w2", LocalDateTime.now());
        assertNotNull(freshToken);
        assertNotEquals(staleToken, freshToken, "mỗi claim phải sinh token riêng (fence per-claim)");
    }

    @Test
    void updateAfterRunClearsClaimState() {
        ScheduledTask saved = h2.repo().save(onceTask("t-after"));
        long id = saved.getId();
        String token = h2.repo().claimTask(id, "w1", LocalDateTime.now().plusSeconds(3600));
        assertNotNull(token);
        LocalDateTime finished = LocalDateTime.now();
        h2.repo().updateAfterRun(id, finished, null, "COMPLETED", null, "w1", token);
        assertEquals("COMPLETED", h2.queryString("SELECT STATUS FROM SYS_SCHEDULED_TASKS WHERE ID=" + id));
        assertNull(h2.queryString("SELECT WORKER_ID FROM SYS_SCHEDULED_TASKS WHERE ID=" + id));
        assertNull(h2.queryString("SELECT CLAIMED_AT FROM SYS_SCHEDULED_TASKS WHERE ID=" + id));
        assertNull(h2.queryString("SELECT CLAIM_TOKEN FROM SYS_SCHEDULED_TASKS WHERE ID=" + id));
    }

    @Test
    void findDueTasksFiltersAndOrders() {
        ScheduledTask a = h2.repo().save(recurringTask("t-due-a"));
        ScheduledTask b = h2.repo().save(recurringTask("t-due-b"));
        ScheduledTask c = h2.repo().save(recurringTask("t-due-c"));
        // Persist priorities through the update path of save().
        a.setPriority(1);
        b.setPriority(5);
        c.setPriority(5);
        h2.repo().save(a);
        h2.repo().save(b);
        h2.repo().save(c);
        LocalDateTime due = LocalDateTime.now().plusSeconds(60);
        h2.repo().updateNextRunAt(a.getId(), due.minusSeconds(10));
        h2.repo().updateNextRunAt(b.getId(), due.minusSeconds(5));
        h2.repo().updateNextRunAt(c.getId(), due.plusSeconds(600)); // future -> excluded

        List<ScheduledTask> dueTasks = h2.repo().findDueTasks(due, 10);
        assertEquals(2, dueTasks.size());
        // Round 3: due-time first (NEXT_RUN_AT ASC), priority chỉ là tiebreak —
        // khớp index (STATUS, NEXT_RUN_AT, PRIORITY DESC) để range scan giới hạn
        // trong các task đã đến hạn, không quét task chưa đến hạn.
        assertEquals(a.getId(), dueTasks.get(0).getId());
        assertEquals(b.getId(), dueTasks.get(1).getId());
    }

    @Test
    void heartbeatUpsertsAndGoesOffline() {
        WorkerInfo worker = WorkerInfo.detect("w-hb", "unknown", "unknown", "unknown", "hb-host",
                null, null, null, "test", "test", "test", "unknown");
        h2.repo().heartbeat(worker, null, null, "ONLINE", null);
        h2.repo().heartbeat(worker, null, null, "ONLINE", null);
        assertEquals(1, Integer.parseInt(h2.queryString("SELECT COUNT(*) FROM SYS_SCHEDULER_WORKERS WHERE WORKER_ID='w-hb'")));
        h2.repo().markWorkerOffline("w-hb");
        assertEquals("OFFLINE", h2.queryString("SELECT STATUS FROM SYS_SCHEDULER_WORKERS WHERE WORKER_ID='w-hb'"));
    }

    @Test
    void executionLogsAreLimitedAndPurgeable() {
        ScheduledTask saved = h2.repo().save(onceTask("t-logs"));
        long id = saved.getId();
        for (int i = 0; i < 5; i++) {
            h2.repo().saveExecutionLog(id, "w1", "SUCCESS", "run " + i, null,
                    LocalDateTime.now().minusMinutes(i), LocalDateTime.now().minusMinutes(i), 10);
        }
        h2.repo().saveExecutionLog(id, "w1", "FAILED", null, "ancient failure",
                LocalDateTime.now().minusDays(40), LocalDateTime.now().minusDays(40), 5);

        assertEquals(5, h2.repo().findLogsByTaskId(id, 5).size());
        assertEquals(6, h2.repo().findLogsByTaskId(id, 100).size());

        h2.repo().purgeLogsBefore(LocalDateTime.now().minusDays(30));
        assertEquals(5, h2.repo().findLogsByTaskId(id, 100).size());
    }

    @Test
    void requestManualRunStampsCorrelationAndConsumesIt() {
        ScheduledTask saved = h2.repo().save(recurringTask("t-manual"));
        long id = saved.getId();
        LocalDateTime triggerAt = LocalDateTime.now();

        assertTrue(h2.repo().requestManualRun(id, "R20260816-abc123", triggerAt, "admin", "{\"batchSize\": 10}"));
        ScheduledTask reloaded = h2.repo().findById(id);
        assertEquals("R20260816-abc123", reloaded.getLastTriggerId());
        assertEquals("MANUAL", reloaded.getLastTriggerType());
        assertEquals("{\"batchSize\": 10}", reloaded.getLastTriggerParams());
        assertNotNull(reloaded.getLastTriggerAt());

        // A finished run consumes the trigger stamp (updateAfterRun clears it).
        // F-07/G4: finalize chỉ ghi được khi row RUNNING của chính worker —
        // claim trước để đúng vòng đời chạy thật (TaskJob claim rồi mới finalize).
        String testToken = h2.repo().claimTask(id, "w-test", LocalDateTime.now().plusSeconds(3600));
        assertNotNull(testToken);
        h2.repo().updateAfterRun(id, triggerAt, triggerAt.plusMinutes(2), "SCHEDULED", 0, "w-test", testToken);
        ScheduledTask afterRun = h2.repo().findById(id);
        assertNull(afterRun.getLastTriggerId());
        assertNull(afterRun.getLastTriggerType());
        assertNull(afterRun.getLastTriggerParams());
    }

    @Test
    void updateAfterRunIsFencedByActiveClaim() {
        // F-07/G4: sau khi claim bị leader thu hồi (row không còn RUNNING và
        // CLAIM_TOKEN đã bị leader dọn), finalize của worker zombie phải no-op
        // — không ghi đè trạng thái đã được thu hồi.
        ScheduledTask saved = h2.repo().save(recurringTask("t-fence"));
        long id = saved.getId();
        String zombieToken = h2.repo().claimTask(id, "w-zombie", LocalDateTime.now().plusSeconds(3600));
        assertNotNull(zombieToken);
        h2.repo().markTaskTimeout(id, "leader", "recovered by leader", null, zombieToken);
        h2.repo().updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2), "SCHEDULED", 0, "w-zombie", zombieToken);
        ScheduledTask after = h2.repo().findById(id);
        assertEquals("TIMEOUT", after.getStatus());
    }

    @Test
    void lateFinalizeFromRecoveredWorkerDoesNotStompNewClaim() {
        // F-07/G4 (PR #12 review fix 1): kịch bản A → recovery/requeue → B claim
        // → A finalize trễ. Finalize của A phải no-op: không đè trạng thái,
        // không xoá claim (WORKER_ID/CLAIMED_AT) của phiên RUNNING đang sống của B.
        ScheduledTask saved = h2.repo().save(recurringTask("t-stomp"));
        long id = saved.getId();
        LocalDateTime bClaimedAt = LocalDateTime.now();
        String tokenA = h2.repo().claimTask(id, "w-a", bClaimedAt);
        assertNotNull(tokenA);
        // Leader thu hồi theo ngữ nghĩa requeue (TaskRecovery): về SCHEDULED.
        h2.repo().markTaskTimeout(id, "leader", "recovered", bClaimedAt.plusMinutes(1), tokenA);
        assertEquals("SCHEDULED", h2.repo().findById(id).getStatus());
        // B claim lại — row RUNNING lần hai với claim mới.
        String tokenB = h2.repo().claimTask(id, "w-b", LocalDateTime.now());
        assertNotNull(tokenB);
        // A finalize trễ, đúng WORKER_ID của A nhưng token là của lần claim cũ:
        // phải bị fence chặn.
        h2.repo().updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2), "SCHEDULED", 0, "w-a", tokenA);
        ScheduledTask after = h2.repo().findById(id);
        assertEquals("RUNNING", after.getStatus());
        assertEquals("w-b", after.getWorkerId());
        assertNotNull(after.getClaimedAt());
        // B finalize đúng claim của mình: vẫn ghi được bình thường.
        h2.repo().updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2), "COMPLETED", 0, "w-b", tokenB);
        assertEquals("COMPLETED", h2.repo().findById(id).getStatus());
    }

    @Test
    void lateFinalizeFromSameWorkerAfterReclaimDoesNotStompNewClaim() {
        // PR #12 review round 2: WORKER_ID không phân biệt hai lần claim của
        // CÙNG một worker — w-a chạy task, bị leader thu hồi (requeue), rồi
        // CHÍNH w-a claim lại. Finalize trễ của lần chạy cũ (token cũ, kể cả
        // null token) phải no-op; chỉ token của lần claim mới ghi được.
        ScheduledTask saved = h2.repo().save(recurringTask("t-same-worker-stomp"));
        long id = saved.getId();
        String oldToken = h2.repo().claimTask(id, "w-a", LocalDateTime.now().plusSeconds(3600));
        assertNotNull(oldToken);
        h2.repo().markTaskTimeout(id, "leader", "recovered", LocalDateTime.now().plusMinutes(1), oldToken);
        assertEquals("SCHEDULED", h2.repo().findById(id).getStatus());
        // Cùng worker claim lại: claim mới phải sinh token mới.
        String newToken = h2.repo().claimTask(id, "w-a", LocalDateTime.now());
        assertNotNull(newToken);
        assertNotEquals(oldToken, newToken, "token phải riêng cho từng claim");
        // Finalize trễ mang token cũ: bị fence chặn hoàn toàn.
        h2.repo().updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2), "COMPLETED", 0, "w-a", oldToken);
        ScheduledTask after = h2.repo().findById(id);
        assertEquals("RUNNING", after.getStatus());
        assertNotNull(after.getClaimedAt());
        // Finalize không mang token (caller cũ) cũng không được đè claim mới.
        h2.repo().updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2), "COMPLETED", 0, "w-a", null);
        assertEquals("RUNNING", h2.repo().findById(id).getStatus());
        // Finalize đúng token của lần claim mới: ghi bình thường.
        h2.repo().updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2), "COMPLETED", 0, "w-a", newToken);
        assertEquals("COMPLETED", h2.repo().findById(id).getStatus());
    }

    @Test
    void markTaskTimeoutIsFencedByClaimTokenFromReadSnapshot() {
        // Review round 3: recovery fence theo claim identity — recovery đọc
        // snapshot với token T1, nhưng giữa lúc đọc và UPDATE, claim cũ hoàn
        // tất và lần chạy mới được claim (token T2). UPDATE mang token T1 phải
        // trượt hoàn toàn: không đổi trạng thái, không dọn claim, KHÔNG ghi log
        // timeout cho lần chạy mới. Chỉ token của claim đang sống mới chuyển
        // được trạng thái.
        ScheduledTask saved = h2.repo().save(recurringTask("t-recovery-fence"));
        long id = saved.getId();
        String oldToken = h2.repo().claimTask(id, "w-old", LocalDateTime.now().plusSeconds(3600));
        assertNotNull(oldToken);
        // Claim cũ hoàn tất (worker kịp finalize trước khi recovery chạy).
        h2.repo().updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2),
                "COMPLETED", 0, "w-old", oldToken);
        assertEquals("COMPLETED", h2.repo().findById(id).getStatus());
        // Dispatch tiếp: lần chạy mới được claim — row RUNNING với token mới.
        h2.repo().updateStatus(id, "SCHEDULED");
        String newToken = h2.repo().claimTask(id, "w-new", LocalDateTime.now().plusSeconds(3600));
        assertNotNull(newToken);
        // Recovery mang token của snapshot CŨ: fence chặn toàn bộ.
        assertFalse(h2.repo().markTaskTimeout(id, "leader", "recovered", null, oldToken));
        ScheduledTask afterMiss = h2.repo().findById(id);
        assertEquals("RUNNING", afterMiss.getStatus());
        assertEquals("w-new", afterMiss.getWorkerId());
        assertNotNull(afterMiss.getClaimedAt());
        assertEquals(0, h2.repo().findLogsByTaskId(id, 10).size(), "fence trượt thì không ghi log TIMEOUT");
        // Recovery với đúng token của claim đang sống: chuyển trạng thái + log.
        assertTrue(h2.repo().markTaskTimeout(id, "leader", "recovered", null, newToken));
        assertEquals("TIMEOUT", h2.repo().findById(id).getStatus());
        com.devhub.batch.core.model.TaskExecutionLog timeoutLog = h2.repo().findLogsByTaskId(id, 10).get(0);
        assertEquals("TIMEOUT", timeoutLog.getStatus());
    }

    @Test
    void requestManualRunRejectedForTerminalStatesOnly() {
        // PAUSED now carries a pending one-shot request instead of being rejected.
        ScheduledTask paused = h2.repo().save(recurringTask("t-manual-paused"));
        h2.repo().updateStatus(paused.getId(), "PAUSED");
        assertTrue(h2.repo().requestManualRun(paused.getId(), "R-x", LocalDateTime.now(), "admin", null));
        assertEquals("PAUSED", h2.repo().findById(paused.getId()).getStatus());

        // Terminal states remain rejected.
        ScheduledTask stopped = h2.repo().save(recurringTask("t-manual-stopped"));
        h2.repo().updateStatus(stopped.getId(), "STOPPED");
        assertFalse(h2.repo().requestManualRun(stopped.getId(), "R-y", LocalDateTime.now(), "admin", null));
    }

    @Test
    void updatePlannedNextRunReachesScheduledAndPausedOnly() {
        ScheduledTask scheduled = h2.repo().save(recurringTask("t-replan-sched"));
        ScheduledTask paused = h2.repo().save(recurringTask("t-replan-paused"));
        h2.repo().updateStatus(paused.getId(), "PAUSED");
        LocalDateTime planned = LocalDateTime.now().plusHours(3).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

        h2.repo().updatePlannedNextRun(scheduled.getId(), planned);
        h2.repo().updatePlannedNextRun(paused.getId(), planned);
        assertEquals(planned, h2.repo().findById(scheduled.getId()).getNextRunAt());
        assertEquals(planned, h2.repo().findById(paused.getId()).getNextRunAt());

        // A RUNNING claim must not be re-planned from the outside.
        ScheduledTask running = h2.repo().save(recurringTask("t-replan-running"));
        h2.repo().claimTask(running.getId(), "w1", LocalDateTime.now().plusSeconds(3600));
        h2.repo().updatePlannedNextRun(running.getId(), planned);
        assertEquals("RUNNING", h2.repo().findById(running.getId()).getStatus());
    }

    @Test
    void executionLogKeepsRunCorrelationAndSnapshot() {
        ScheduledTask saved = h2.repo().save(onceTask("t-runlog"));
        long id = saved.getId();
        com.devhub.batch.core.model.TaskExecutionLog entry = new com.devhub.batch.core.model.TaskExecutionLog();
        entry.setTaskId(id);
        entry.setWorkerId("w1");
        entry.setStatus("FAILED");
        entry.setErrorMessage("boom");
        entry.setStartedAt(LocalDateTime.now().minusSeconds(2));
        entry.setFinishedAt(LocalDateTime.now());
        entry.setDurationMs(2000L);
        entry.setRunId("R20260816-def456");
        entry.setTriggerType("MANUAL");
        entry.setParametersSnapshot("{\"apiKey\": \"***MASKED***\", \"batchSize\": 10}");
        h2.repo().saveExecutionLog(entry);

        var logs = h2.repo().findLogsByTaskId(id, 1);
        assertEquals(1, logs.size());
        assertEquals("R20260816-def456", logs.get(0).getRunId());
        assertEquals("MANUAL", logs.get(0).getTriggerType());
        assertEquals("{\"apiKey\": \"***MASKED***\", \"batchSize\": 10}", logs.get(0).getParametersSnapshot());
    }
}
