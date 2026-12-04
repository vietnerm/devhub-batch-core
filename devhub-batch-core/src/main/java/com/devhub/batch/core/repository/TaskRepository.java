package com.devhub.batch.core.repository;

import com.devhub.batch.core.model.ScheduledTask;
import com.devhub.batch.core.model.TaskExecutionLog;
import com.devhub.batch.core.model.WorkerInfo;

import java.time.LocalDateTime;
import java.util.List;

/** Repository contract for the standalone scheduler (multi-worker safe). */
public interface TaskRepository {

    List<ScheduledTask> findAll();
    List<ScheduledTask> findByStatus(String status);
    List<ScheduledTask> findRunningTasks();
    ScheduledTask findById(Long id);
    ScheduledTask save(ScheduledTask task);
    void updateStatus(Long taskId, String status);
    /**
     * Finalize a finished run: persist last/next run and clear the claim.
     *
     * F-07/G4 (PR #12 review fix 1) + round 2 (claim token): finalize chỉ ghi
     * được khi row còn STATUS='RUNNING' VÀ claim của chính caller: WORKER_ID
     * khớp VÀ CLAIM_TOKEN khớp theo nghĩa NULL-safe. WORKER_ID thôi là chưa đủ
     * — cùng một worker claim lại task (sau recovery/requeue) tạo claim MỚI với
     * token MỚI; finalize trễ của lần chạy cũ (token cũ) phải no-op thay vì đè
     * lên phiên RUNNING mới. Token null chỉ khớp row legacy chưa từng có token
     * (trước migration). workerId=null chỉ dành cho test/legacy — khi đó chỉ
     * còn fence STATUS='RUNNING'.
     */
    default void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun, String status) {
        updateAfterRun(taskId, lastRun, nextRun, status, null, null, null);
    }

    /**
     * Same as above, also persisting the dead-letter counter. attemptCount null
     * keeps the current ATTEMPT_COUNT; 0 resets it after a success.
     */
    default void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun, String status, Integer attemptCount) {
        updateAfterRun(taskId, lastRun, nextRun, status, attemptCount, null, null);
    }

    /** Canonical form: attemptCount + claim fence (workerId + claim token). */
    void updateAfterRun(Long taskId, LocalDateTime lastRun, LocalDateTime nextRun, String status,
                        Integer attemptCount, String workerId, String claimToken);
    /** Leader-only: move an unclaimed, overdue task forward per its misfire policy. */
    void updateNextRunAt(Long taskId, LocalDateTime nextRunAt);
    void delete(Long taskId);

    /**
     * Atomic claim: exactly one concurrent caller wins. A claim is allowed when
     * the row is claimable and either unclaimed or its claim is stale
     * (CLAIMED_AT older than staleClaimBefore, SCHEDULED rows only):
     * <ul>
     *   <li>SCHEDULED — the regular dispatch path (due cron / manual bump);</li>
     *   <li>PAUSED / ERROR / TIMEOUT / DEAD — only while carrying a pending
     *       MANUAL run request stamp (one-shot test run); the row's current
     *       status is preserved into PRE_RUN_STATUS so the run can restore it.</li>
     * </ul>
     * A RUNNING row is never claimable — concurrent runs are impossible.
     *
     * Returns the claim token of the winning claim (null khi claim thua).
     * Token phải được truyền nguyên vẹn vào {@link #updateAfterRun} — fence
     * per-claim (PR #12 review round 2): WORKER_ID không phân biệt hai lần
     * claim của cùng một worker, CLAIM_TOKEN thì có.
     */
    String claimTask(Long taskId, String workerId, LocalDateTime staleClaimBefore);
    void clearTaskClaim(Long taskId);

    /**
     * Marks a stale RUNNING run. With requeueNextRun null the task ends as
     * TIMEOUT; otherwise it returns to SCHEDULED at the given time.
     *
     * Round 3 (PR #12 review): fence theo claim identity — {@code claimToken}
     * là token của claim mà caller ĐÃ ĐỌC (từ findRunningTasks). Chỉ row vẫn
     * còn RUNNING với đúng claim đó mới được chuyển trạng thái; nếu claim cũ
     * hoàn tất và lần chạy mới được claim giữa lúc đọc và UPDATE, UPDATE trượt
     * (token khác) — lần chạy mới không bị đánh TIMEOUT, không bị dọn claim.
     * Guard NULL-safe giống {@link #updateAfterRun}: token null chỉ khớp row
     * legacy chưa từng có token.
     *
     * @return true khi update thực sự chuyển trạng thái (caller chỉ được tính
     *         affected và ghi log timeout khi true — false nghĩa là fence trượt).
     */
    boolean markTaskTimeout(Long taskId, String byWorkerId, String message, LocalDateTime requeueNextRun,
                            String claimToken);

    void saveLog(Long taskId, String status, String result, String error);
    void saveExecutionLog(Long taskId, String workerId, String status, String result, String error,
                          LocalDateTime startedAt, LocalDateTime finishedAt, long durationMs);

    /**
     * Rich execution log insert: carries the run correlation id (runId), the
     * trigger type (MANUAL/SCHEDULED) and the masked effective parameter
     * snapshot used by this run.
     */
    default void saveExecutionLog(TaskExecutionLog log) {
        saveExecutionLog(log.getTaskId(), log.getWorkerId(), log.getStatus(), log.getResult(),
                log.getErrorMessage(), log.getStartedAt(), log.getFinishedAt(),
                log.getDurationMs() == null ? 0L : log.getDurationMs());
    }
    List<TaskExecutionLog> findLogsByTaskId(Long taskId, int limit);
    void purgeLogsBefore(LocalDateTime before);

    /**
     * Run-now request (Y5-safe). Atomically stamps the run-request correlation
     * (runId, MANUAL trigger, requester, masked effective parameter snapshot).
     *
     * One-shot semantics per status:
     *  - SCHEDULED: NEXT_RUN_AT moves to the requested instant so the regular
     *    dispatch loop picks it up immediately; the row stays SCHEDULED.
     *  - PAUSED / ERROR / TIMEOUT / DEAD: NEXT_RUN_AT and STATUS stay untouched
     *    — the request rides in the trigger stamp and is dispatched by
     *    {@link #findPendingManualRuns(int)}; after the run the row returns to
     *    its pre-run status (never silently re-enabled).
     *
     * Rejected (false, no exception) when the row is RUNNING/STOPPED/COMPLETED
     * or already carries a pending manual request — callers translate that
     * into a 409 conflict instead of overwriting the earlier request.
     */
    boolean requestManualRun(Long taskId, String runId, LocalDateTime triggerAtUtc,
                             String triggeredBy, String paramsSnapshot);

    /**
     * Re-plan NEXT_RUN_AT after a schedule edit while the row is SCHEDULED or
     * PAUSED (edit lifecycle keeps PAUSED tasks paused, but their stored next
     * run must follow the new cron/timezone). Never touches RUNNING claims.
     */
    void updatePlannedNextRun(Long taskId, LocalDateTime nextRunAtUtc);


    /** Tasks due for dispatch (SCHEDULED with NEXT_RUN_AT <= dueBefore). */
    List<ScheduledTask> findDueTasks(LocalDateTime dueBefore, int limit);
    /** Unclaimed, overdue SCHEDULED tasks for the leader misfire loop. */
    List<ScheduledTask> findOverdueUnclaimed(LocalDateTime before, int limit);

    /**
     * Pending one-shot manual runs parked on non-scheduled rows (PAUSED, ERROR,
     * TIMEOUT, DEAD): rows carrying a MANUAL trigger stamp that no worker has
     * claimed yet, oldest request first. Never includes SCHEDULED rows — those
     * are dispatched through the regular due loop.
     */
    List<ScheduledTask> findPendingManualRuns(int limit);

    void heartbeat(WorkerInfo worker, Long currentTaskId, String currentTaskName, String status, String error);
    void markWorkerOffline(String workerId);
    void markStaleWorkers(LocalDateTime heartbeatOlderThan);
}
