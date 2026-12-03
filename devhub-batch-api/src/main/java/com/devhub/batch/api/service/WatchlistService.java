package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.WatchlistDao;
import com.devhub.batch.api.dto.WatchlistDtos.AddWatchRequest;
import com.devhub.batch.api.dto.WatchlistDtos.TaskWatch;
import com.devhub.batch.api.dto.WatchlistDtos.WatchlistDetail;
import com.devhub.batch.api.dto.WatchlistDtos.WatchlistItem;
import com.devhub.batch.api.dto.WatchlistDtos.WorkerWatch;
import org.springframework.stereotype.Service;
import vn.io.devhub.flowsql.FlowSqlException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Watchlist rules ("Dashboard của riêng tôi"): pin tasks/workers per user,
 * serve the enriched snapshot for the dashboard widget.
 *
 *  - Both roles may watch (VIEWER theo dõi là use case chính); chỉ thao tác
 *    trên watchlist của CHÍNH MÌNH (username từ token, không nhận username
 *    từ request).
 *  - ENTITY_TYPE ∈ {TASK, WORKER}; TASK id phải là số và phải tồn tại,
 *    WORKER phải còn trong registry — pin một entity không tồn tại bị từ
 *    chối 404 thay vì tạo row "ma".
 *  - Giới hạn {@value WatchlistDao#MAX_ITEMS_PER_USER} pin mỗi user → 409
 *    khi vượt (chống phình dashboard widget).
 *  - POST idempotent: pin trùng trả về row hiện có (không 409, UX mượt khi
 *    double-click / render race).
 */
@Service
public class WatchlistService {

    public static final String TYPE_TASK = "TASK";
    public static final String TYPE_WORKER = "WORKER";

    private static final Set<String> ENTITY_TYPES = Set.of(TYPE_TASK, TYPE_WORKER);

    private final WatchlistDao dao;

    public WatchlistService(WatchlistDao dao) {
        this.dao = dao;
    }

    public List<WatchlistItem> list(String username) {
        return dao.listFor(username);
    }

    public WatchlistItem add(String username, AddWatchRequest request) {
        String entityType = normalizeType(request == null ? null : request.entityType());
        String entityId = requiredEntityId(request == null ? null : request.entityId(), entityType);

        WatchlistItem existing = dao.findFor(username, entityType, entityId);
        if (existing != null) return existing; // idempotent

        ensureEntityExists(entityType, entityId);

        // Soft cap: check-then-insert không atomic — 2 request song song ở
        // ngưỡng 49 có thể vượt lên 51 vài ms. Chấp nhận cho MVP (hard cap
        // cần SELECT ... FOR UPDATE hoặc trigger); UNIQUE vẫn chặn pin trùng.
        if (dao.countFor(username) >= WatchlistDao.MAX_ITEMS_PER_USER) {
            throw ApiException.conflict(
                    "Danh sách theo dõi đã đạt tối đa " + WatchlistDao.MAX_ITEMS_PER_USER + " mục — "
                            + "bỏ bớt pin trước khi thêm mới. (watchlist limit reached)",
                    "WATCHLIST_LIMIT");
        }
        try {
            return dao.insert(username, entityType, entityId);
        } catch (FlowSqlException e) {
            // Concurrent idempotency: request song song vừa pin cùng entity —
            // UNIQUE (UK_USER_WATCH) chặn bản insert sau; trả về row đã có
            // thay vì để 500. Race khác loại (không phải duplicate key) rethrow.
            if (!isDuplicateKey(e)) throw e;
            WatchlistItem raced = dao.findFor(username, entityType, entityId);
            if (raced == null) throw e;
            return raced;
        }
    }

    /** True khi cause-chain của FlowSqlException là UNIQUE/DuplicateKey (SQLState 23505). */
    private static boolean isDuplicateKey(FlowSqlException e) {
        Throwable cause = e.getCause();
        while (cause != null) {
            if (cause instanceof java.sql.SQLException sql) {
                String state = sql.getSQLState();
                String msg = sql.getMessage() == null ? "" : sql.getMessage().toLowerCase();
                if ("23505".equals(state) || msg.contains("duplicate") || msg.contains("unique")) {
                    return true;
                }
            }
            cause = cause.getCause();
        }
        return false;
    }

    public int remove(String username, String entityType, String entityId) {
        String normalizedType = normalizeType(entityType);
        String id = requiredEntityId(entityId, normalizedType);
        return dao.delete(username, normalizedType, id);
    }

    public WatchlistDetail detail(String username) {
        List<WatchlistItem> items = dao.listFor(username);

        List<Long> taskIds = new ArrayList<>();
        List<String> workerIds = new ArrayList<>();
        Set<Long> taskIdsSet = new LinkedHashSet<>();
        for (WatchlistItem item : items) {
            if (TYPE_TASK.equals(item.entityType())) {
                Long id = asTaskId(item.entityId());
                if (id != null && taskIdsSet.add(id)) taskIds.add(id);
            } else {
                workerIds.add(item.entityId());
            }
        }

        List<TaskWatch> tasks = dao.taskWatches(taskIds);
        List<WorkerWatch> workers = dao.workerWatches(workerIds);

        // Pin không còn entity tương ứng (task đã xóa / worker đã deregister):
        // report đúng tên thay vì âm thầm làm mất row của user.
        Set<Long> foundTaskIds = new LinkedHashSet<>();
        for (TaskWatch t : tasks) foundTaskIds.add(t.id());
        List<Long> missingTasks = new ArrayList<>();
        for (Long id : taskIds) if (!foundTaskIds.contains(id)) missingTasks.add(id);

        Set<String> foundWorkerIds = new LinkedHashSet<>();
        for (WorkerWatch w : workers) foundWorkerIds.add(w.workerId());
        List<String> missingWorkers = new ArrayList<>();
        for (String id : workerIds) if (!foundWorkerIds.contains(id)) missingWorkers.add(id);

        return new WatchlistDetail(tasks, workers, missingTasks, missingWorkers, LocalDateTime.now());
    }

    /* --- validation -------------------------------------------------------- */

    private static String normalizeType(String raw) {
        String type = raw == null ? "" : raw.trim().toUpperCase();
        if (!ENTITY_TYPES.contains(type)) {
            throw ApiException.badRequest(
                    "entityType phải là TASK hoặc WORKER (got: " + (raw == null ? "null" : raw) + ")");
        }
        return type;
    }

    private static String requiredEntityId(String raw, String entityType) {
        String id = raw == null ? "" : raw.trim();
        if (id.isEmpty()) {
            throw ApiException.badRequest("entityId is required (bắt buộc cho " + entityType + ")");
        }
        if (TYPE_TASK.equals(entityType)) {
            if (asTaskId(id) == null) {
                throw ApiException.badRequest("entityId của TASK phải là số (task id numeric): " + id);
            }
        }
        return id;
    }

    private void ensureEntityExists(String entityType, String entityId) {
        if (TYPE_TASK.equals(entityType)) {
            long taskId = Long.parseLong(entityId);
            if (!dao.taskExists(taskId)) {
                throw ApiException.notFound("Không tìm thấy task #" + entityId + " — không thể theo dõi "
                        + "(task " + entityId + " does not exist)");
            }
        } else if (!dao.workerExists(entityId)) {
            throw ApiException.notFound("Không tìm thấy worker " + entityId + " — không thể theo dõi "
                    + "(worker " + entityId + " is not registered)");
        }
    }

    private static Long asTaskId(String raw) {
        try {
            long value = Long.parseLong(raw);
            return value > 0 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
