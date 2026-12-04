package com.devhub.batch.core.repository;

import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.model.TaskExecutionLog;
import com.devhub.batch.core.model.WorkerInfo;
import com.devhub.batch.core.repository.map.ScheduledTaskRowMapper;
import com.devhub.batch.core.repository.map.TaskExecutionLogRowMapper;
import com.devhub.batch.core.schedule.SchedulePlanner;
import com.devhub.batch.core.schedule.ScheduleValidator;
import com.devhub.batch.core.support.SqlDiagnostics;
import com.devhub.batch.core.support.Times;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vn.io.devhub.flowsql.DataSet;
import vn.io.devhub.flowsql.FlowSqlException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static vn.io.devhub.flowsql.DataSet.params;

/**
 * FlowSQL implementation — plain SQL with {@code :name} parameters over the
 * HikariCP pool managed by {@link DataSet} (no Spring/JPA, no hand-rolled
 * JDBC plumbing).
 *
 * The claim is a single conditional UPDATE (atomic in MySQL and H2):
 * exactly one concurrent worker can move a SCHEDULED task to RUNNING.
 */
public class JdbcTaskRepository implements TaskRepository {

    private static final Logger log = LoggerFactory.getLogger(JdbcTaskRepository.class);

    private final DataSet db;
    private final ScheduledTaskRowMapper taskMapper = ScheduledTaskRowMapper.INSTANCE;
    private final TaskExecutionLogRowMapper logMapper = TaskExecutionLogRowMapper.INSTANCE;

    public JdbcTaskRepository(DataSet db) {
        this.db = db;
    }

    /* ---------- Query ---------- */

    @Override
    public List<ScheduledTask> findAll() {
        return taskMapper.fromRows(db.query("SELECT * FROM SYS_SCHEDULED_TASKS ORDER BY ID"));
    }

    @Override
    public List<ScheduledTask> findByStatus(String status) {
        return taskMapper.fromRows(db.query(
                "SELECT * FROM SYS_SCHEDULED_TASKS WHERE STATUS = :status ORDER BY PRIORITY DESC, ID",
                params("status", status)));
    }

    @Override
    public List<ScheduledTask> findRunningTasks() {
        return taskMapper.fromRows(db.query(
                "SELECT * FROM SYS_SCHEDULED_TASKS WHERE STATUS = 'RUNNING' ORDER BY CLAIMED_AT ASC"));
    }

    @Override
    public ScheduledTask findById(Long id) {
        return db.queryOne("SELECT * FROM SYS_SCHEDULED_TASKS WHERE ID = :id", params("id", id))
                .map(taskMapper::fromRow)
                .orElse(null);
    }

    @Override
    public List<ScheduledTask> findDueTasks(LocalDateTime dueBefore, int limit) {
        // Round 3 (PR #12 review): ORDER BY NEXT_RUN_AT ASC, PRIORITY DESC khớp
        // IDX_TASKS_DUE (STATUS, NEXT_RUN_AT, PRIORITY DESC) — điều kiện
        // NEXT_RUN_AT <= :due là range scan thật, chỉ chạm task đã đến hạn;
        // priority là tiebreak cùng mốc giờ (dispatch đến-hạn-trước, chống đói
        // task quá hạn lâu). Priority-first cũ bắt index quét mọi entry
        // SCHEDULED (kể cả chưa đến hạn) rồi mới lọc qua ICP.
        return taskMapper.fromRows(db.query(
                "SELECT * FROM SYS_SCHEDULED_TASKS WHERE STATUS = 'SCHEDULED' "
                + "AND NEXT_RUN_AT IS NOT NULL AND NEXT_RUN_AT <= :due "
                + "ORDER BY NEXT_RUN_AT ASC, PRIORITY DESC LIMIT :lim",
                params("due", dueBefore, "lim", limit)));
    }

    @Override
    public List<ScheduledTask> findOverdueUnclaimed(LocalDateTime before, int limit) {
        return taskMapper.fromRows(db.query(
                "SELECT * FROM SYS_SCHEDULED_TASKS WHERE STATUS = 'SCHEDULED' "
                + "AND NEXT_RUN_AT IS NOT NULL AND NEXT_RUN_AT < :before "
                + "AND (WORKER_ID IS NULL OR WORKER_ID = '') LIMIT :lim",
                params("before", before, "lim", limit)));
    }

    @Override
    public List<ScheduledTask> findPendingManualRuns(int limit) {
        // One-shot manual requests parked on non-scheduled rows: PAUSED and the
        // failed states keep their status while waiting for a worker; SCHEDULED
        // rows are intentionally excluded (dispatched via the regular due loop).
        return taskMapper.fromRows(db.query(
                "SELECT * FROM SYS_SCHEDULED_TASKS WHERE LAST_TRIGGER_TYPE = 'MANUAL' "
                + "AND LAST_TRIGGER_ID IS NOT NULL "
                + "AND STATUS IN ('PAUSED','ERROR','TIMEOUT','DEAD') "
                + "ORDER BY LAST_TRIGGER_AT ASC, ID ASC LIMIT :lim",
                params("lim", limit)));
    }

    /* ---------- Mutation ---------- */

    @Override
    public ScheduledTask save(ScheduledTask task) {
        if (task.getId() == null) return insert(task);
        return update(task);
    }

    private ScheduledTask insert(ScheduledTask task) {
        validateSchedule(task);
        LocalDateTime nextRun = SchedulePlanner.initialNextRun(task, Times.nowUtc());
        String sql = "INSERT INTO SYS_SCHEDULED_TASKS "
                + "(FUNCTION_CODE,FUNCTION_NAME,TASK_NAME,BEAN_CLASS,SCHEDULE_TYPE,CRON_EXPRESSION,SCHEDULED_TIME,"
                + "START_AT,END_AT,TIMEZONE,MISFIRE_POLICY,STATUS,PRIORITY,DESCRIPTION,NEXT_RUN_AT,REQUEUE_ON_FAILURE,"
                + "TIMEOUT_SECONDS,ATTEMPT_COUNT,MAX_ATTEMPT,PARAMETERS) "
                + "VALUES (:functionCode,:functionName,:taskName,:beanClass,:scheduleType,:cronExpression,:scheduledTime,"
                + ":startAt,:endAt,:timezone,:misfirePolicy,:status,:priority,:description,:nextRunAt,:requeueOnFailure,"
                + ":timeoutSeconds,:attemptCount,:maxAttempt,:parameters)";
        try {
            Object key = db.insert(sql, params(
                    "functionCode", task.getFunctionCode(),
                    "functionName", task.getFunctionName(),
                    "taskName", task.getTaskName(),
                    "beanClass", task.getBeanClass(),
                    "scheduleType", task.getScheduleType(),
                    "cronExpression", task.getCronExpression(),
                    "scheduledTime", task.getScheduledTime(),
                    "startAt", task.getStartAt(),
                    "endAt", task.getEndAt(),
                    "timezone", defaultTimezone(task),
                    "misfirePolicy", defaultMisfire(task),
                    "status", task.getStatus() != null ? task.getStatus() : "SCHEDULED",
                    "priority", task.getPriority() != null ? task.getPriority() : 0,
                    "description", task.getDescription(),
                    "nextRunAt", nextRun,
                    "requeueOnFailure", task.isRequeueOnFailure(),
                    "timeoutSeconds", task.effectiveTimeoutSeconds(),
                    "attemptCount", 0,
                    "maxAttempt", task.getMaxAttempt() != null && task.getMaxAttempt() > 0 ? task.getMaxAttempt() : 1,
                    "parameters", task.getParameters()));
            task.setNextRunAt(nextRun);
            if (key instanceof Number n) task.setId(n.longValue());
        } catch (FlowSqlException e) {
            throw new RepositoryException("Insert task failed: " + e.getMessage(), e);
        }
        return task;
    }

    private ScheduledTask update(ScheduledTask task) {
        validateSchedule(task);
        String sql = "UPDATE SYS_SCHEDULED_TASKS SET "
                + "FUNCTION_CODE=:functionCode,FUNCTION_NAME=:functionName,TASK_NAME=:taskName,BEAN_CLASS=:beanClass,"
                + "SCHEDULE_TYPE=:scheduleType,CRON_EXPRESSION=:cronExpression,SCHEDULED_TIME=:scheduledTime,"
                + "START_AT=:startAt,END_AT=:endAt,TIMEZONE=:timezone,MISFIRE_POLICY=:misfirePolicy,STATUS=:status,"
                + "PRIORITY=:priority,DESCRIPTION=:description,REQUEUE_ON_FAILURE=:requeueOnFailure,"
                + "TIMEOUT_SECONDS=:timeoutSeconds,MAX_ATTEMPT=:maxAttempt,PARAMETERS=:parameters,"
                + "UPDATED_AT=:updatedAt "
                + "WHERE ID=:id";
        try {
            db.execute(sql, params(
                    "functionCode", task.getFunctionCode(),
                    "functionName", task.getFunctionName(),
                    "taskName", task.getTaskName(),
                    "beanClass", task.getBeanClass(),
                    "scheduleType", task.getScheduleType(),
                    "cronExpression", task.getCronExpression(),
                    "scheduledTime", task.getScheduledTime(),
                    "startAt", task.getStartAt(),
                    "endAt", task.getEndAt(),
                    "timezone", defaultTimezone(task),
                    "misfirePolicy", defaultMisfire(task),
                    "status", task.getStatus() != null ? task.getStatus() : "SCHEDULED",
                    "priority", task.getPriority() != null ? task.getPriority() : 0,
                    "description", task.getDescription(),
                    "requeueOnFailure", task.isRequeueOnFailure(),
                    "timeoutSeconds", task.effectiveTimeoutSeconds(),
                    "maxAttempt", task.getMaxAttempt() != null && task.getMaxAttempt() > 0 ? task.getMaxAttempt() : 1,
                    "parameters", task.getParameters(),
                    "updatedAt", Times.nowUtc(),
                    "id", task.getId()));
        } catch (FlowSqlException e) {
            throw new RepositoryException("Update task failed: " + e.getMessage(), e);
        }
        return task;
    }

    @Override
    public void updateStatus(Long taskId, String status) {
        String sql = "UPDATE SYS_SCHEDULED_TASKS SET STATUS = :status, "
                + "WORKER_ID = CASE WHEN :status IN ('SCHEDULED','PAUSED','STOPPED') THEN NULL ELSE WORKER_ID END, "
                + "CLAIMED_AT = CASE WHEN :status IN ('SCHEDULED','PAUSED','STOPPED') THEN NULL ELSE CLAIMED_AT END "
                + "WHERE ID = :id";
        executeUpdate(sql, params("status", status, "id", taskId));
    }

    @Override
    public void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun, String status,
                               Integer attemptCount, String workerId, String claimToken) {
        // The finished run consumed its run request: clear the trigger stamp so
        // the board stops flagging the task as a pending/active manual run, and
        // restore-ready state by dropping the one-shot pre-run snapshot too.
        String clearTrigger = "LAST_TRIGGER_ID=NULL, LAST_TRIGGER_TYPE=NULL, LAST_TRIGGER_AT=NULL, "
                + "LAST_TRIGGERED_BY=NULL, LAST_TRIGGER_PARAMS=NULL, PRE_RUN_STATUS=NULL";
        // F-07/G4 (PR #12 review fix 1): finalize chỉ hợp lệ khi caller vẫn giữ
        // claim — row phải còn RUNNING và (khi có workerId) claim của chính nó.
        // Worker A bị leader thu hồi rồi worker B claim lại: finalize trễ của A
        // phải no-op, không được xoá WORKER_ID/CLAIMED_AT hay đè trạng thái
        // phiên RUNNING của B. workerId null (test/legacy) = fence STATUS thôi.
        // Round 2 fence (PR #12 review): WORKER_ID + CLAIM_TOKEN với equality
        // NULL-safe — cùng worker claim lại cũng sinh token mới, nên finalize
        // trễ của token cũ no-op; token null chỉ khớp row legacy (CLAIM_TOKEN
        // NULL, trước migration).
        boolean identityKnown = workerId != null && !workerId.isBlank();
        String claimGuard = identityKnown
                ? " AND WORKER_ID=:workerId AND ((:claimToken IS NULL AND CLAIM_TOKEN IS NULL) OR CLAIM_TOKEN=:claimToken)"
                : "";
        if (attemptCount != null) {
            String sql = "UPDATE SYS_SCHEDULED_TASKS SET STATUS=:status, LAST_RUN_AT=:lastRun, NEXT_RUN_AT=:nextRun, "
                    + "ATTEMPT_COUNT=:attemptCount, WORKER_ID=NULL, CLAIMED_AT=NULL, CLAIM_TOKEN=NULL, " + clearTrigger
                    + " WHERE ID=:id AND STATUS='RUNNING'" + claimGuard;
            executeUpdate(sql, identityKnown
                    ? params("status", status, "lastRun", lastRun, "nextRun", nextRun,
                            "attemptCount", attemptCount, "id", taskId, "workerId", workerId, "claimToken", claimToken)
                    : params("status", status, "lastRun", lastRun, "nextRun", nextRun,
                            "attemptCount", attemptCount, "id", taskId));
        } else {
            String sql = "UPDATE SYS_SCHEDULED_TASKS SET STATUS=:status, LAST_RUN_AT=:lastRun, NEXT_RUN_AT=:nextRun, "
                    + "WORKER_ID=NULL, CLAIMED_AT=NULL, CLAIM_TOKEN=NULL, " + clearTrigger
                    + " WHERE ID=:id AND STATUS='RUNNING'" + claimGuard;
            executeUpdate(sql, identityKnown
                    ? params("status", status, "lastRun", lastRun, "nextRun", nextRun,
                            "id", taskId, "workerId", workerId, "claimToken", claimToken)
                    : params("status", status, "lastRun", lastRun, "nextRun", nextRun, "id", taskId));
        }
    }

    @Override
    public void updateNextRunAt(Long taskId, LocalDateTime nextRunAt) {
        String sql = "UPDATE SYS_SCHEDULED_TASKS SET NEXT_RUN_AT=:nextRun, STATUS='SCHEDULED' "
                + "WHERE ID=:id AND STATUS='SCHEDULED'";
        executeUpdate(sql, params("nextRun", nextRunAt, "id", taskId));
    }

    @Override
    public boolean requestManualRun(Long taskId, String runId, LocalDateTime triggerAtUtc,
                                    String triggeredBy, String paramsSnapshot) {
        // Single atomic statement = the request is either fully recorded (with
        // its runId) or rejected — never a half-written state:
        //  - claimable statuses only: SCHEDULED, PAUSED, ERROR, TIMEOUT, DEAD
        //  - LAST_TRIGGER_ID IS NULL guards against overwriting a pending or
        //    active run request (second click loses the race, first runId wins)
        //  - NEXT_RUN_AT is only pulled forward for SCHEDULED rows; PAUSED and
        //    failed rows keep their stored plan untouched (one-shot semantics).
        String sql = "UPDATE SYS_SCHEDULED_TASKS SET "
                + "NEXT_RUN_AT = CASE WHEN STATUS = 'SCHEDULED' THEN :triggerAt ELSE NEXT_RUN_AT END, "
                + "LAST_TRIGGER_ID=:runId, LAST_TRIGGER_TYPE='MANUAL', LAST_TRIGGER_AT=:triggerAt, "
                + "LAST_TRIGGERED_BY=:triggeredBy, LAST_TRIGGER_PARAMS=:params "
                + "WHERE ID=:id AND STATUS IN ('SCHEDULED','PAUSED','ERROR','TIMEOUT','DEAD') "
                + "AND LAST_TRIGGER_ID IS NULL";
        try {
            return db.execute(sql, params(
                    "triggerAt", triggerAtUtc,
                    "runId", runId,
                    "triggeredBy", triggeredBy,
                    "params", paramsSnapshot,
                    "id", taskId)) == 1;
        } catch (FlowSqlException e) {
            SqlDiagnostics.Diagnostic d = SqlDiagnostics.describe(e);
            log.error(SqlDiagnostics.logFragment("requestManualRun", taskId, runId, d), e);
            throw new RepositoryException("requestManualRun failed [code=" + d.code()
                    + ", sqlState=" + d.sqlState() + ", errorCode=" + d.errorCode()
                    + "]: " + d.rootMessage(), e);
        }
    }

    @Override
    public void updatePlannedNextRun(Long taskId, LocalDateTime nextRunAtUtc) {
        // Schedule-edit re-plan: valid for SCHEDULED and PAUSED rows only —
        // a RUNNING claim keeps its planned finish semantics untouched.
        String sql = "UPDATE SYS_SCHEDULED_TASKS SET NEXT_RUN_AT=:nextRun "
                + "WHERE ID=:id AND STATUS IN ('SCHEDULED','PAUSED')";
        executeUpdate(sql, params("nextRun", nextRunAtUtc, "id", taskId));
    }

    @Override
    public String claimTask(Long taskId, String workerId, LocalDateTime staleClaimBefore) {
        // Two claim paths, one atomic statement:
        //  - SCHEDULED rows: regular dispatch (cron due or manual NEXT_RUN_AT bump);
        //  - PAUSED/ERROR/TIMEOUT/DEAD rows: only with a pending MANUAL run request
        //    stamp — the one-shot test run. The claimed row's status is saved into
        //    PRE_RUN_STATUS so TaskJob restores it when the run finishes.
        // A stale-claim takeover stays limited to SCHEDULED rows (failed-state
        // rows carry only diagnostic worker ids, never live claims).
        // Fence token riêng cho TỪNG lần claim (PR #12 review round 2): token
        // mới mỗi claim nên finalize trễ của lần chạy cũ — kể cả CÙNG worker —
        // không thể đè lên phiên RUNNING mới.
        String claimToken = java.util.UUID.randomUUID().toString();
        String sql = "UPDATE SYS_SCHEDULED_TASKS SET STATUS='RUNNING', WORKER_ID=:worker, CLAIMED_AT=:claimedAt, "
                + "CLAIM_TOKEN=:claimToken, "
                + "PRE_RUN_STATUS = CASE WHEN STATUS IN ('PAUSED','ERROR','TIMEOUT','DEAD') THEN STATUS ELSE PRE_RUN_STATUS END "
                + "WHERE ID=:id AND ("
                + "(STATUS = 'SCHEDULED' AND (WORKER_ID IS NULL OR WORKER_ID='' OR CLAIMED_AT < :staleBefore)) "
                + "OR (STATUS IN ('PAUSED','ERROR','TIMEOUT','DEAD') "
                + "AND LAST_TRIGGER_TYPE='MANUAL' AND LAST_TRIGGER_ID IS NOT NULL)"
                + ")";
        try {
            return db.execute(sql, params(
                    "worker", workerId,
                    "claimedAt", Times.nowUtc(),
                    "claimToken", claimToken,
                    "id", taskId,
                    "staleBefore", staleClaimBefore)) == 1 ? claimToken : null;
        } catch (FlowSqlException e) {
            SqlDiagnostics.Diagnostic d = SqlDiagnostics.describe(e);
            log.error(SqlDiagnostics.logFragment("claimTask", taskId, null, d), e);
            throw new RepositoryException("claimTask failed [code=" + d.code()
                    + ", sqlState=" + d.sqlState() + ", errorCode=" + d.errorCode()
                    + "]: " + d.rootMessage(), e);
        }
    }

    @Override
    public void clearTaskClaim(Long taskId) {
        executeUpdate("UPDATE SYS_SCHEDULED_TASKS SET WORKER_ID=NULL, CLAIMED_AT=NULL, CLAIM_TOKEN=NULL WHERE ID=:id",
                params("id", taskId));
    }

    @Override
    public boolean markTaskTimeout(Long taskId, String byWorkerId, String message, LocalDateTime requeueNextRun,
                                   String claimToken) {
        // Review round 3 (PR #12): fence theo claim identity — ID + STATUS thôi
        // là chưa đủ: claim cũ hoàn tất và một lần chạy mới được claim giữa lúc
        // recovery đọc và UPDATE thì UPDATE này sẽ bắn nhầm lần chạy MỚI (đánh
        // TIMEOUT + xoá claim token + ghi log timeout sai). Guard NULL-safe như
        // updateAfterRun: token null chỉ khớp row legacy (CLAIM_TOKEN NULL).
        String claimGuard = " AND ((:claimToken IS NULL AND CLAIM_TOKEN IS NULL) OR CLAIM_TOKEN = :claimToken)";
        int rows;
        if (requeueNextRun != null) {
            rows = executeUpdate("UPDATE SYS_SCHEDULED_TASKS SET STATUS='SCHEDULED', WORKER_ID=NULL, CLAIMED_AT=NULL, "
                    + "CLAIM_TOKEN=NULL, NEXT_RUN_AT=:nextRun WHERE ID=:id AND STATUS='RUNNING'" + claimGuard,
                    params("nextRun", requeueNextRun, "id", taskId, "claimToken", claimToken));
        } else {
            rows = executeUpdate("UPDATE SYS_SCHEDULED_TASKS SET STATUS='TIMEOUT', WORKER_ID=:worker, CLAIMED_AT=NULL, "
                    + "CLAIM_TOKEN=NULL, "
                    + "LAST_TRIGGER_ID=NULL, LAST_TRIGGER_TYPE=NULL, LAST_TRIGGER_AT=NULL, LAST_TRIGGERED_BY=NULL, "
                    + "LAST_TRIGGER_PARAMS=NULL, PRE_RUN_STATUS=NULL "
                    + "WHERE ID=:id AND STATUS='RUNNING'" + claimGuard,
                    params("worker", byWorkerId, "id", taskId, "claimToken", claimToken));
        }
        // Chỉ ghi log TIMEOUT khi update thật sự chuyển trạng thái; fence trượt
        // (run đã hoàn tất / đã bị claim lại với token mới) thì không log.
        if (rows > 0) {
            saveExecutionLog(taskId, byWorkerId, "TIMEOUT", null, message, Times.nowUtc(), Times.nowUtc(), 0);
        }
        return rows > 0;
    }

    @Override
    public void delete(Long taskId) {
        executeUpdate("DELETE FROM SYS_SCHEDULED_TASKS WHERE ID = :id", params("id", taskId));
    }

    /* ---------- Logs ---------- */

    @Override
    public void saveLog(Long taskId, String status, String result, String error) {
        saveExecutionLog(taskId, null, status, result, error, Times.nowUtc(), Times.nowUtc(), 0);
    }

    @Override
    public void saveExecutionLog(Long taskId, String workerId, String status, String result, String error,
                                 LocalDateTime startedAt, LocalDateTime finishedAt, long durationMs) {
        TaskExecutionLog log = new TaskExecutionLog();
        log.setTaskId(taskId);
        log.setWorkerId(workerId);
        log.setStatus(status);
        log.setResult(result);
        log.setErrorMessage(error);
        log.setStartedAt(startedAt);
        log.setFinishedAt(finishedAt);
        log.setDurationMs(durationMs);
        saveExecutionLog(log);
    }

    @Override
    public void saveExecutionLog(TaskExecutionLog entry) {
        if (entry.getExecutedAt() == null) entry.setExecutedAt(entry.getFinishedAt() == null ? Times.nowUtc() : entry.getFinishedAt());
        String sql = "INSERT INTO SYS_TASK_EXECUTION_LOGS "
                + "(TASK_ID,WORKER_ID,STATUS,RESULT,ERROR_MESSAGE,EXECUTED_AT,STARTED_AT,FINISHED_AT,DURATION_MS,"
                + "RUN_ID,TRIGGER_TYPE,PARAMETERS_SNAPSHOT) "
                + "VALUES (:taskId,:workerId,:status,:result,:errorMessage,:executedAt,:startedAt,:finishedAt,:durationMs,"
                + ":runId,:triggerType,:parametersSnapshot)";
        // F-06: mất log = mất lịch sử chạy at-least-once — thử lại tối đa 3 lần
        // trước khi từ bỏ (không ném: caller gồm leader tick/finally, không thể
        // rollback); lỗi cuối vẫn ghi log.error để được cảnh báo qua giám sát.
        for (int attempt = 1; ; attempt++) {
            try {
                db.execute(sql, params(
                        "taskId", entry.getTaskId(),
                        "workerId", entry.getWorkerId(),
                        "status", entry.getStatus(),
                        "result", entry.getResult(),
                        "errorMessage", entry.getErrorMessage(),
                        "executedAt", entry.getExecutedAt(),
                        "startedAt", entry.getStartedAt(),
                        "finishedAt", entry.getFinishedAt(),
                        "durationMs", entry.getDurationMs() == null ? 0L : entry.getDurationMs(),
                        "runId", entry.getRunId(),
                        "triggerType", entry.getTriggerType(),
                        "parametersSnapshot", entry.getParametersSnapshot()));
                return;
            } catch (FlowSqlException e) {
                if (attempt >= 3) {
                    log.error("saveExecutionLog failed after {} attempts: {}", attempt, e.getMessage());
                    return;
                }
                log.warn("saveExecutionLog retry #{}: {}", attempt, e.getMessage());
            }
        }
    }

    @Override
    public List<TaskExecutionLog> findLogsByTaskId(Long taskId, int limit) {
        return logMapper.fromRows(db.query(
                "SELECT * FROM SYS_TASK_EXECUTION_LOGS WHERE TASK_ID = :taskId "
                + "ORDER BY EXECUTED_AT DESC, ID DESC LIMIT :lim",
                params("taskId", taskId, "lim", limit)));
    }

    @Override
    public void purgeLogsBefore(LocalDateTime before) {
        // F-04: purge theo slice LIMIT 2000 dòng/lượt để không tạo transaction
        // dài giữ undo/gap lock cả cửa sổ retention (B2 trong báo cáo); leader
        // tick chạy lại mỗi giờ nên phần dư được tiếp tục ở tick sau.
        final int batch = 2000;
        int deleted, passes = 0;
        do {
            deleted = executeUpdate("DELETE FROM SYS_TASK_EXECUTION_LOGS WHERE EXECUTED_AT < :before LIMIT :batch",
                    params("before", before, "batch", batch));
            passes++;
        } while (deleted >= batch && passes < 1000);
        if (deleted >= batch && passes >= 1000) {
            log.warn("purgeLogsBefore did not finish in {} passes; continuing next tick", passes);
        }
    }

    /* ---------- Worker registry ---------- */

    @Override
    public void heartbeat(WorkerInfo worker, Long currentTaskId, String currentTaskName, String status, String error) {
        // Portable upsert: update first, insert when the worker row is new.
        // (No MySQL-only ON DUPLICATE KEY syntax, so H2 unit tests behave the same.)
        String update = "UPDATE SYS_SCHEDULER_WORKERS SET "
                + "OWNER_ID=:ownerId,OWNER_NAME=:ownerName,OWNER_EMAIL=:ownerEmail,MACHINE_NAME=:machineName,"
                + "HOSTNAME=:machineName,PRIVATE_IP=:privateIp,PUBLIC_IP=:publicIp,MAC_ADDRESS=:macAddress,"
                + "OS_NAME=:osName,OS_VERSION=:osVersion,OS_ARCH=:osArch,JAVA_VERSION=:javaVersion,"
                + "JAVA_VENDOR=:javaVendor,APP_VERSION=:appVersion,ENVIRONMENT=:environment,LOCATION=:location,"
                + "CONTAINER_ID=:containerId,PID=:pid,RUNTIME_ID=:runtimeId,STATUS=:status,"
                + "CURRENT_TASK_ID=:currentTaskId,CURRENT_TASK_NAME=:currentTaskName,LAST_ERROR=:lastError,"
                + "LAST_HEARTBEAT_AT=:heartbeatAt WHERE WORKER_ID=:workerId";
        String insert = "INSERT INTO SYS_SCHEDULER_WORKERS "
                + "(WORKER_ID,OWNER_ID,OWNER_NAME,OWNER_EMAIL,MACHINE_NAME,HOSTNAME,PRIVATE_IP,PUBLIC_IP,MAC_ADDRESS,"
                + "OS_NAME,OS_VERSION,OS_ARCH,JAVA_VERSION,JAVA_VENDOR,APP_VERSION,ENVIRONMENT,LOCATION,CONTAINER_ID,"
                + "PID,RUNTIME_ID,STATUS,CURRENT_TASK_ID,CURRENT_TASK_NAME,LAST_HEARTBEAT_AT,LAST_ERROR) "
                + "VALUES (:workerId,:ownerId,:ownerName,:ownerEmail,:machineName,:machineName,:privateIp,:publicIp,"
                + ":macAddress,:osName,:osVersion,:osArch,:javaVersion,:javaVendor,:appVersion,:environment,:location,"
                + ":containerId,:pid,:runtimeId,:status,:currentTaskId,:currentTaskName,:heartbeatAt,:lastError)";
        try {
            int updated = db.execute(update, workerParams(worker, currentTaskId, currentTaskName, status, error,
                    Times.nowUtc()));
            if (updated == 0) {
                db.execute(insert, workerParams(worker, currentTaskId, currentTaskName, status, error, Times.nowUtc()));
            }
        } catch (FlowSqlException e) {
            log.error("heartbeat failed: {}", e.getMessage());
        }
    }

    @Override
    public void markWorkerOffline(String workerId) {
        String sql = "UPDATE SYS_SCHEDULER_WORKERS SET STATUS='OFFLINE', CURRENT_TASK_ID=NULL, CURRENT_TASK_NAME=NULL, "
                + "LAST_HEARTBEAT_AT=:heartbeatAt WHERE WORKER_ID=:workerId";
        try {
            db.execute(sql, params("heartbeatAt", Times.nowUtc(), "workerId", workerId));
        } catch (FlowSqlException e) {
            log.error("markWorkerOffline failed: {}", e.getMessage());
        }
    }

    @Override
    public void markStaleWorkers(LocalDateTime heartbeatOlderThan) {
        String sql = "UPDATE SYS_SCHEDULER_WORKERS SET STATUS='STALE' "
                + "WHERE STATUS='ONLINE' AND LAST_HEARTBEAT_AT < :before";
        try {
            db.execute(sql, params("before", heartbeatOlderThan));
        } catch (FlowSqlException e) {
            log.error("markStaleWorkers failed: {}", e.getMessage());
        }
    }

    /* ---------- Helpers ---------- */

    /** Worker heartbeat parameters — shared by the update and insert halves of the upsert. */
    private Map<String, Object> workerParams(WorkerInfo w, Long taskId, String taskName, String status,
                                             String error, LocalDateTime heartbeatAt) {
        return params(
                "workerId", w.getWorkerId(),
                "ownerId", w.getOwnerId(),
                "ownerName", w.getOwnerName(),
                "ownerEmail", w.getOwnerEmail(),
                "machineName", w.getMachineName(),
                "privateIp", w.getPrivateIp(),
                "publicIp", w.getPublicIp(),
                "macAddress", w.getMacAddress(),
                "osName", w.getOsName(),
                "osVersion", w.getOsVersion(),
                "osArch", w.getOsArch(),
                "javaVersion", w.getJavaVersion(),
                "javaVendor", w.getJavaVendor(),
                "appVersion", w.getAppVersion(),
                "environment", w.getEnvironment(),
                "location", w.getLocation(),
                "containerId", w.getContainerId(),
                "pid", w.getPid(),
                "runtimeId", w.getRuntimeId(),
                "status", status,
                "currentTaskId", taskId,
                "currentTaskName", taskName,
                "lastError", error,
                "heartbeatAt", heartbeatAt);
    }

    private int executeUpdate(String sql, Map<String, Object> p) {
        try {
            return db.execute(sql, p);
        } catch (FlowSqlException e) {
            throw new RepositoryException("Update failed: " + sql, e);
        }
    }

    private void validateSchedule(ScheduledTask task) {
        String type = ScheduleValidator.normalizeType(task.getScheduleType(), task.getCronExpression(), task.getScheduledTime());
        ScheduleValidator.Result result = ScheduleValidator.validate(type, task.getCronExpression(), task.getScheduledTime(),
                task.getStartAt(), task.getEndAt(), task.getDescription());
        if (!result.valid()) {
            throw new IllegalArgumentException("Invalid schedule for task '" + task.getTaskName() + "': " + result.message());
        }
        String tzError = ScheduleValidator.validateTimezone(task.getTimezone());
        if (tzError != null) {
            throw new IllegalArgumentException("Invalid schedule for task '" + task.getTaskName() + "': " + tzError);
        }
        String misfireError = ScheduleValidator.validateMisfirePolicy(task.getMisfirePolicy());
        if (misfireError != null) {
            throw new IllegalArgumentException("Invalid schedule for task '" + task.getTaskName() + "': " + misfireError);
        }
        task.setScheduleType(result.scheduleType());
        if (ScheduleValidator.ONCE.equals(result.scheduleType())) task.setCronExpression(null);
        else task.setScheduledTime(null);
    }

    private String defaultTimezone(ScheduledTask task) {
        return task.getTimezone() == null || task.getTimezone().isBlank() ? "Asia/Ho_Chi_Minh" : task.getTimezone();
    }

    private String defaultMisfire(ScheduledTask task) {
        return task.getMisfirePolicy() == null || task.getMisfirePolicy().isBlank() ? "FIRE_NOW" : task.getMisfirePolicy();
    }

    /** Unchecked wrapper so repository signatures stay clean (FlowSqlException -> RepositoryException). */
    public static class RepositoryException extends RuntimeException {
        public RepositoryException(String message, Throwable cause) { super(message, cause); }
    }
}
