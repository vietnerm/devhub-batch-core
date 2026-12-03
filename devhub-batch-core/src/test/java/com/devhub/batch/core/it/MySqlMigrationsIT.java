package com.devhub.batch.core.it;

import com.devhub.batch.core.TaskJob;
import com.devhub.batch.core.RetryPolicy;
import com.devhub.batch.core.migrate.DatabaseMigrator;
import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.model.TaskExecutionLog;
import com.devhub.batch.core.repository.JdbcTaskRepository;
import com.devhub.batch.core.repository.TaskRepository;
import com.devhub.batch.core.schedule.ScheduleValidator;
import com.devhub.batch.core.support.NoopRunner;
import org.junit.jupiter.api.Test;
import vn.io.devhub.flowsql.DataSet;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration test against a real MySQL 8: runs the production migration
 * scripts, then executes a task end-to-end through TaskJob.
 *
 * Skipped automatically when no Docker daemon is available (e.g. local dev);
 * the GitHub Actions ubuntu runners always provide Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
class MySqlMigrationsIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0");

    private static DataSet dataSet() {
        return DataSet.mysql()
                .jdbcUrl(MYSQL.getJdbcUrl())
                .user(MYSQL.getUsername())
                .pass(MYSQL.getPassword())
                .maxPoolSize(4)
                .poolName("it-mysql");
    }

    @Test
    void migrationsAreIdempotentAndSchedulerExecutesEndToEnd() {
        try (DataSet db = dataSet()) {
            DatabaseMigrator migrator = new DatabaseMigrator(db);

            List<String> firstRun = migrator.migrate();
            assertTrue(firstRun.contains("V20260815__batch_core_schema.sql"));

            // Second run must apply nothing (idempotent).
            List<String> secondRun = migrator.migrate();
            assertEquals(0, secondRun.size(), "migrations must not reapply");

            TaskRepository repo = new JdbcTaskRepository(db);

            ScheduledTask task = new ScheduledTask();
            task.setTaskName("it_noop_once");
            task.setBeanClass(NoopRunner.class.getName());
            task.setScheduleType(ScheduleValidator.ONCE);
            task.setScheduledTime(LocalDateTime.now().plusSeconds(60));
            task.setStatus("SCHEDULED");
            task.setDescription("IT end-to-end");
            task = repo.save(task);
            assertNotNull(task.getId());
            assertNotNull(task.getNextRunAt());

            // Execute synchronously through the real engine path.
            new TaskJob(repo, task.getId(), "it-worker", null, null, new RetryPolicy(3, 60)).run();

            assertEquals("COMPLETED",
                    repo.findById(task.getId()).getStatus(),
                    "ONCE task must end COMPLETED after a successful run");
            List<TaskExecutionLog> logs = repo.findLogsByTaskId(task.getId(), 1);
            assertEquals(1, logs.size());
            assertEquals("SUCCESS", logs.get(0).getStatus());
            assertEquals("it-worker", logs.get(0).getWorkerId());
        }
    }

    @Test
    void claimIsAtomicOnRealMySQL() throws Exception {
        try (DataSet db = dataSet()) {
            new DatabaseMigrator(db).migrate();
            TaskRepository repo = new JdbcTaskRepository(db);

            ScheduledTask task = new ScheduledTask();
            task.setTaskName("it_claim_race");
            task.setBeanClass(NoopRunner.class.getName());
            task.setScheduleType(ScheduleValidator.RECURRING);
            task.setCronExpression("0 */2 * * * *");
            task.setStatus("SCHEDULED");
            task.setDescription("IT claim race");
            task = repo.save(task);

            long claimedTaskId = task.getId();

            int threads = 4;
            java.util.concurrent.atomic.AtomicInteger winners = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(threads);
            try (java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads)) {
                for (int i = 0; i < threads; i++) {
                    final String worker = "it-w" + i;
                    pool.submit(() -> {
                        ready.countDown();
                        try { ready.await(); } catch (InterruptedException ignored) { }
                        if (repo.claimTask(claimedTaskId, worker, LocalDateTime.now().plusSeconds(3600)) != null) {
                            winners.incrementAndGet();
                        }
                    });
                }
                pool.shutdown();
                assertTrue(pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS));
            }
            assertEquals(1, winners.get(), "exactly one concurrent claimer must win on MySQL");
        }
    }

    @Test
    void sameWorkerReclaimIsFencedByClaimTokenOnRealMySQL() {
        // PR #12 review round 2: WORKER_ID không phân biệt hai lần claim của
        // CÙNG một worker. Trên MySQL thật: claim → leader requeue → chính
        // worker đó claim lại → finalize trễ của lần chạy cũ phải no-op.
        try (DataSet db = dataSet()) {
            new DatabaseMigrator(db).migrate();
            TaskRepository repo = new JdbcTaskRepository(db);

            ScheduledTask task = new ScheduledTask();
            task.setTaskName("it_claim_token_fence");
            task.setBeanClass(NoopRunner.class.getName());
            task.setScheduleType(ScheduleValidator.RECURRING);
            task.setCronExpression("0 */2 * * * *");
            task.setStatus("SCHEDULED");
            task.setDescription("IT claim token fence");
            task = repo.save(task);
            long id = task.getId();

            String oldToken = repo.claimTask(id, "it-w-a", LocalDateTime.now().plusSeconds(3600));
            assertNotNull(oldToken);
            // Leader recovery requeue: về SCHEDULED, claim (kể cả token) đã dọn.
            repo.markTaskTimeout(id, "leader", "recovered", LocalDateTime.now().plusMinutes(1));
            assertEquals("SCHEDULED", repo.findById(id).getStatus());
            // Cùng worker claim lại: token mới phải khác token cũ.
            String newToken = repo.claimTask(id, "it-w-a", LocalDateTime.now());
            assertNotNull(newToken);
            assertTrue(!newToken.equals(oldToken), "mỗi claim một token riêng");
            // Finalize trễ mang token cũ: no-op trên MySQL thật.
            repo.updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2),
                    "COMPLETED", 0, "it-w-a", oldToken);
            assertEquals("RUNNING", repo.findById(id).getStatus());
            // Finalize không mang token (caller cũ): cũng không được đè claim mới.
            repo.updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2),
                    "COMPLETED", 0, "it-w-a", null);
            assertEquals("RUNNING", repo.findById(id).getStatus());
            // Finalize đúng token mới: ghi bình thường.
            repo.updateAfterRun(id, LocalDateTime.now(), LocalDateTime.now().plusMinutes(2),
                    "COMPLETED", 0, "it-w-a", newToken);
            assertEquals("COMPLETED", repo.findById(id).getStatus());
        }
    }

    @Test
    void statsAggregationAndDueTaskExplainOnRealMySQL() {
        // Manus review round 2: SQL aggregation giờ (F-09) và hiệu quả index
        // due-task (G1) phải được kiểm chứng trên MySQL thật, không chỉ H2.
        try (DataSet db = dataSet()) {
            new DatabaseMigrator(db).migrate();
            TaskRepository repo = new JdbcTaskRepository(db);

            ScheduledTask task = new ScheduledTask();
            task.setTaskName("it_stats_explain");
            task.setBeanClass(NoopRunner.class.getName());
            task.setScheduleType(ScheduleValidator.RECURRING);
            task.setCronExpression("0 */2 * * * *");
            task.setStatus("SCHEDULED");
            task.setPriority(5);
            task.setDescription("IT stats aggregation + EXPLAIN");
            task = repo.save(task);
            repo.updateNextRunAt(task.getId(), LocalDateTime.now().minusSeconds(5));

            LocalDateTime hour = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS)
                    .minusHours(1);
            repo.saveExecutionLog(task.getId(), "it-w", "SUCCESS", "ok", null,
                    hour, hour.plusMinutes(1), 60_000);
            repo.saveExecutionLog(task.getId(), "it-w", "FAILED", null, "boom",
                    hour, hour.plusMinutes(1), 30_000);
            repo.saveExecutionLog(task.getId(), "it-w", "SUCCESS", "ok", null,
                    hour, hour.plusMinutes(1), 45_000);

            // F-09 — SQL aggregation thật: bucket giờ + đếm theo STATUS.
            List<Map<String, Object>> buckets = db.query(
                    "SELECT DATE_FORMAT(EXECUTED_AT, '%Y-%m-%d %H:00') AS BUCKET, STATUS, COUNT(*) AS C "
                            + "FROM SYS_TASK_EXECUTION_LOGS WHERE EXECUTED_AT >= :since "
                            + "GROUP BY DATE_FORMAT(EXECUTED_AT, '%Y-%m-%d %H:00'), STATUS",
                    Map.of("since", hour));
            assertEquals(2, buckets.size(), "1 giờ × 2 status = 2 bucket rows");
            long success = 0;
            long failed = 0;
            for (Map<String, Object> row : buckets) {
                if ("SUCCESS".equals(String.valueOf(row.get("status")))) {
                    success = ((Number) row.get("c")).longValue();
                }
                if ("FAILED".equals(String.valueOf(row.get("status")))) {
                    failed = ((Number) row.get("c")).longValue();
                }
            }
            assertEquals(2, success);
            assertEquals(1, failed);

            // G1 — EXPLAIN findDueTasks: phải chọn IDX_TASKS_DUE, không filesort.
            List<Map<String, Object>> explain = db.query(
                    "EXPLAIN SELECT * FROM SYS_SCHEDULED_TASKS WHERE STATUS = 'SCHEDULED' "
                            + "AND NEXT_RUN_AT IS NOT NULL AND NEXT_RUN_AT <= :due "
                            + "ORDER BY PRIORITY DESC, NEXT_RUN_AT ASC LIMIT 5",
                    Map.of("due", LocalDateTime.now()));
            assertEquals(1, explain.size());
            assertEquals("IDX_TASKS_DUE", String.valueOf(explain.get(0).get("key")),
                    "EXPLAIN phải chọn IDX_TASKS_DUE trên MySQL thật");
            String extra = String.valueOf(explain.get(0).get("extra"));
            assertTrue(!extra.toLowerCase().contains("filesort"),
                    "ORDER BY (PRIORITY DESC, NEXT_RUN_AT ASC) phải đi theo index, không filesort");
        }
    }
}
