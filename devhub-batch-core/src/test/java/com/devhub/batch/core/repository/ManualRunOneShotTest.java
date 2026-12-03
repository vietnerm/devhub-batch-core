package com.devhub.batch.core.repository;

import com.devhub.batch.core.TaskJob;
import com.devhub.batch.core.RetryPolicy;
import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.model.TaskExecutionLog;
import com.devhub.batch.core.repository.JdbcTaskRepository.RepositoryException;
import com.devhub.batch.core.schedule.ScheduleValidator;
import com.devhub.batch.core.support.H2Support;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.FlowSqlException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One-shot manual runs on non-scheduled rows (PAUSED / ERROR / TIMEOUT / DEAD):
 * request acceptance policy, atomic no-overwrite guarantee, pre-run status
 * capture and restore, pending-request queueing, and the schema-mismatch
 * diagnostic that turns "requestManualRun failed" into a named cause.
 */
class ManualRunOneShotTest {

    private final H2Support h2 = H2Support.create();

    @AfterEach
    void tearDown() {
        h2.close();
    }

    private ScheduledTask task(String name, String status) {
        ScheduledTask t = new ScheduledTask();
        t.setTaskName(name);
        t.setBeanClass("com.devhub.batch.core.support.NoopRunner");
        t.setScheduleType(ScheduleValidator.RECURRING);
        t.setCronExpression("0 0 3 * * *");
        t.setStatus(status);
        t.setNextRunAt(LocalDateTime.now().plusHours(2));
        t.setDescription("one-shot manual run test");
        return t;
    }

    /** save() computes NEXT_RUN_AT itself, so persist then force the planned value. */
    private ScheduledTask saveWithPlan(String name, String status) {
        ScheduledTask saved = h2.repo().save(task(name, status));
        LocalDateTime planned = LocalDateTime.now().plusHours(2)
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        h2.update("UPDATE SYS_SCHEDULED_TASKS SET NEXT_RUN_AT = :p, STATUS = :s WHERE ID = :id",
                DataSet.params("p", planned, "s", status, "id", saved.getId()));
        saved.setNextRunAt(planned);
        return saved;
    }

    @Test
    void requestAcceptedForEveryOneShotStatusWithoutTouchingStatusOrPlan() {
        for (String status : List.of("PAUSED", "ERROR", "TIMEOUT", "DEAD")) {
            ScheduledTask saved = saveWithPlan("t-one-" + status.toLowerCase(), status);
            LocalDateTime planned = saved.getNextRunAt();

            assertTrue(h2.repo().requestManualRun(saved.getId(), "R-" + status, LocalDateTime.now(), "admin", null),
                    status + " must accept a one-shot run request");

            ScheduledTask after = h2.repo().findById(saved.getId());
            assertEquals(status, after.getStatus(), status + " must be preserved while the request waits");
            assertEquals(planned, after.getNextRunAt(), status + " must keep its stored plan untouched");
            assertEquals("R-" + status, after.getLastTriggerId());
            assertEquals("MANUAL", after.getLastTriggerType());
            assertEquals("admin", after.getLastTriggeredBy());
            assertNull(after.getPreRunStatus(), "PRE_RUN_STATUS is only captured at claim time");
        }
    }

    @Test
    void scheduledRequestStillBumpsNextRunAt() {
        ScheduledTask saved = h2.repo().save(task("t-one-sched", "SCHEDULED"));
        LocalDateTime before = saved.getNextRunAt();
        assertTrue(h2.repo().requestManualRun(saved.getId(), "R-sched", LocalDateTime.now(), "admin", null));
        ScheduledTask after = h2.repo().findById(saved.getId());
        assertEquals("SCHEDULED", after.getStatus());
        assertTrue(after.getNextRunAt().isBefore(before), "NEXT_RUN_AT moves to now for SCHEDULED rows");
    }

    @Test
    void secondRequestNeverOverwritesPendingRequest() {
        ScheduledTask saved = saveWithPlan("t-one-dup", "PAUSED");
        assertTrue(h2.repo().requestManualRun(saved.getId(), "R-first", LocalDateTime.now(), "admin", null));
        assertFalse(h2.repo().requestManualRun(saved.getId(), "R-second", LocalDateTime.now(), "admin", null),
                "pending request must not be overwritten");
        assertEquals("R-first", h2.repo().findById(saved.getId()).getLastTriggerId());
    }

    @Test
    void runningTaskRejectsNewRequests() {
        ScheduledTask saved = h2.repo().save(task("t-one-running", "RUNNING"));
        assertFalse(h2.repo().requestManualRun(saved.getId(), "R-race", LocalDateTime.now(), "admin", null),
                "a RUNNING row is never claimable twice");
        assertEquals("RUNNING", h2.repo().findById(saved.getId()).getStatus());
    }

    @Test
    void claimFromFailedStateCapturesPreRunStatusAndRunRestoresIt() {
        ScheduledTask saved = saveWithPlan("t-one-lifecycle", "PAUSED");
        long id = saved.getId();
        LocalDateTime planned = saved.getNextRunAt();

        assertTrue(h2.repo().requestManualRun(id, "R-life", LocalDateTime.now(), "admin", null));

        // The pending request is visible to the dispatch loop.
        List<ScheduledTask> pending = h2.repo().findPendingManualRuns(10);
        assertEquals(1, pending.size());
        assertEquals(id, pending.get(0).getId());

        // Claim: PAUSED -> RUNNING with the restore target captured.
        assertNotNull(h2.repo().claimTask(id, "w1", LocalDateTime.now().plusSeconds(3600)));
        ScheduledTask running = h2.repo().findById(id);
        assertEquals("RUNNING", running.getStatus());
        assertEquals("PAUSED", running.getPreRunStatus());
        assertEquals("R-life", running.getLastTriggerId());

        // Run finished: pre-run status restored, stamps and snapshot cleared.
        h2.repo().updateAfterRun(id, LocalDateTime.now(), running.getNextRunAt(), running.getPreRunStatus(), null);
        ScheduledTask restored = h2.repo().findById(id);
        assertEquals("PAUSED", restored.getStatus(), "one-shot run must restore the pre-run status");
        assertEquals(planned, restored.getNextRunAt(), "NEXT_RUN_AT must survive the one-shot run");
        assertNull(restored.getPreRunStatus());
        assertNull(restored.getLastTriggerId());
        assertNull(restored.getWorkerId());
        assertNull(restored.getClaimedAt());
    }

    @Test
    void pendingManualRunsExcludesScheduledRows() {
        ScheduledTask scheduled = h2.repo().save(task("t-pend-sched", "SCHEDULED"));
        ScheduledTask paused = h2.repo().save(task("t-pend-paused", "PAUSED"));
        h2.repo().requestManualRun(scheduled.getId(), "R-s", LocalDateTime.now(), "admin", null);
        h2.repo().requestManualRun(paused.getId(), "R-p", LocalDateTime.now(), "admin", null);

        List<ScheduledTask> pending = h2.repo().findPendingManualRuns(10);
        assertEquals(1, pending.size(), "SCHEDULED rows dispatch via the due loop, not this queue");
        assertEquals(paused.getId(), pending.get(0).getId());
    }

    @Test
    void taskJobOneShotRunFromPausedKeepsPausedAndLogsRunId() {
        ScheduledTask saved = h2.repo().save(task("t-job-paused", "PAUSED"));
        long id = saved.getId();
        String maskedSnapshot = "{\"batchSize\": 10, \"apiToken\": \"***MASKED***\"}";
        h2.repo().requestManualRun(id, "R-job", LocalDateTime.now(), "admin", maskedSnapshot);

        TaskJob job = new TaskJob(h2.repo(), id, "w-test", null, null, new RetryPolicy(3, 60));
        job.run();

        ScheduledTask after = h2.repo().findById(id);
        assertEquals("PAUSED", after.getStatus(), "one-shot test run must not re-enable the schedule");
        assertNull(after.getPreRunStatus());

        List<TaskExecutionLog> logs = h2.repo().findLogsByTaskId(id, 5);
        assertEquals(1, logs.size());
        assertEquals("R-job", logs.get(0).getRunId(), "execution log must carry the request's runId");
        assertEquals("MANUAL", logs.get(0).getTriggerType());
        assertEquals("SUCCESS", logs.get(0).getStatus());
        assertEquals(maskedSnapshot, logs.get(0).getParametersSnapshot(),
                "the run's masked parameter snapshot must be stored");
    }

    @Test
    void taskJobOneShotRunFromErrorFailureKeepsErrorDiagnostic() {
        ScheduledTask saved = h2.repo().save(task("t-job-error", "ERROR"));
        long id = saved.getId();
        h2.update("UPDATE SYS_SCHEDULED_TASKS SET BEAN_CLASS = :b WHERE ID = :id",
                DataSet.params("b", "com.devhub.batch.core.support.FailingRunner", "id", id));
        h2.repo().requestManualRun(id, "R-fail", LocalDateTime.now(), "admin", null);

        TaskJob job = new TaskJob(h2.repo(), id, "w-test", null, null, new RetryPolicy(3, 60));
        job.run();

        ScheduledTask after = h2.repo().findById(id);
        assertEquals("ERROR", after.getStatus(), "failed test run keeps the diagnostic state");
        assertEquals(0, after.getAttemptCount() == null ? 0 : after.getAttemptCount(),
                "one-shot runs must not move the dead-letter counter");

        List<TaskExecutionLog> logs = h2.repo().findLogsByTaskId(id, 5);
        assertEquals(1, logs.size());
        assertEquals("FAILED", logs.get(0).getStatus());
        assertEquals("R-fail", logs.get(0).getRunId());
        assertTrue(logs.get(0).getErrorMessage().contains("simulated failure"));
    }

    /**
     * The regression that started this ticket: an UPDATE naming columns the
     * database does not have must surface a named diagnostic (code + SQLState
     * + root cause), not a bare "requestManualRun failed".
     */
    @Test
    void missingColumnsProduceNamedSchemaDiagnostic() {
        String legacyDb = "batch_legacy_" + Long.toUnsignedString(System.nanoTime());
        DataSet legacy = DataSet.h2(legacyDb)
                .jdbcUrl("jdbc:h2:mem:" + legacyDb
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1")
                .user("sa").pass("").maxPoolSize(4).poolName("h2-legacy-" + legacyDb);
        try {
            // Pre-V20260816 table shape: no PARAMETERS / LAST_TRIGGER_* / PRE_RUN_STATUS.
            legacy.execute("CREATE TABLE SYS_SCHEDULED_TASKS ("
                    + "ID BIGINT PRIMARY KEY AUTO_INCREMENT, TASK_NAME VARCHAR(100) NOT NULL, "
                    + "BEAN_CLASS VARCHAR(255) NOT NULL, SCHEDULE_TYPE VARCHAR(20), CRON_EXPRESSION VARCHAR(50), "
                    + "SCHEDULED_TIME DATETIME, TIMEZONE VARCHAR(64), MISFIRE_POLICY VARCHAR(24), "
                    + "STATUS VARCHAR(20), PRIORITY INT, DESCRIPTION TEXT, REQUEUE_ON_FAILURE TINYINT, "
                    + "ATTEMPT_COUNT INT, MAX_ATTEMPT INT, TIMEOUT_SECONDS INT, "
                    + "WORKER_ID VARCHAR(120), CLAIMED_AT DATETIME, LAST_RUN_AT DATETIME, NEXT_RUN_AT DATETIME, "
                    + "CREATED_AT DATETIME, UPDATED_AT DATETIME)");

            JdbcTaskRepository repo = new JdbcTaskRepository(legacy);
            RepositoryException e = org.junit.jupiter.api.Assertions.assertThrows(RepositoryException.class,
                    () -> repo.requestManualRun(1L, "R-legacy", LocalDateTime.now(), "admin", null));
            assertTrue(e.getMessage().contains("requestManualRun failed"), "message names the operation");
            assertTrue(e.getMessage().contains("DB_SCHEMA_MISMATCH"), "classification code present: " + e.getMessage());
            assertTrue(e.getMessage().contains("sqlState="), "SQLState present: " + e.getMessage());
            assertTrue(e.getMessage().contains("LAST_TRIGGER"), "root cause names the missing column: " + e.getMessage());
            assertTrue(e.getCause() instanceof FlowSqlException);
        } finally {
            legacy.close();
        }
    }
}
