package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.WatchlistDao;
import com.devhub.batch.api.dto.WatchlistDtos.AddWatchRequest;
import com.devhub.batch.api.dto.WatchlistDtos.TaskWatch;
import com.devhub.batch.api.dto.WatchlistDtos.WatchlistDetail;
import com.devhub.batch.api.dto.WatchlistDtos.WatchlistItem;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Watchlist rules exercised against a hand-rolled in-memory DAO stub
 * (same style as TaskServiceTest): validation, idempotent pin, 404 trên
 * entity lạ, cap 50, và detail enrichment với missing reporting.
 */
class WatchlistServiceTest {

    /** In-memory WatchlistDao stub — mirrors SQL uniqueness + FK checks. */
    private static class StubDao extends WatchlistDao {
        final Map<String, WatchlistItem> rows = new LinkedHashMap<>();
        final Map<Long, Boolean> tasks = new LinkedHashMap<>();
        final Map<String, Boolean> workers = new LinkedHashMap<>();
        long seq = 0;

        StubDao() {
            super(null); // DataSet unused in the stub
        }

        @Override
        public List<WatchlistItem> listFor(String username) {
            return rows.values().stream()
                    .filter(i -> i.username().equals(username))
                    .toList();
        }

        @Override
        public WatchlistItem findFor(String username, String entityType, String entityId) {
            return rows.get(username + "|" + entityType + "|" + entityId);
        }

        @Override
        public WatchlistItem insert(String username, String entityType, String entityId) {
            WatchlistItem item = new WatchlistItem(++seq, username, entityType, entityId, LocalDateTime.now());
            rows.put(username + "|" + entityType + "|" + entityId, item);
            return item;
        }

        @Override
        public int delete(String username, String entityType, String entityId) {
            return rows.remove(username + "|" + entityType + "|" + entityId) != null ? 1 : 0;
        }

        @Override
        public int countFor(String username) {
            return (int) rows.values().stream().filter(i -> i.username().equals(username)).count();
        }

        @Override
        public boolean taskExists(long taskId) {
            return tasks.getOrDefault(taskId, false);
        }

        @Override
        public boolean workerExists(String workerId) {
            return workers.getOrDefault(workerId, false);
        }

        @Override
        public List<TaskWatch> taskWatches(List<Long> taskIds) {
            List<TaskWatch> out = new ArrayList<>();
            for (Long id : taskIds) {
                if (tasks.getOrDefault(id, false)) {
                    out.add(new TaskWatch(id, "task-" + id, "SCHEDULED", null,
                            LocalDateTime.now(), LocalDateTime.now().plusHours(1),
                            10, 8, 80.0, 1200L));
                }
            }
            return out;
        }

        @Override
        public List<com.devhub.batch.api.dto.WatchlistDtos.WorkerWatch> workerWatches(List<String> workerIds) {
            List<com.devhub.batch.api.dto.WatchlistDtos.WorkerWatch> out = new ArrayList<>();
            for (String id : workerIds) {
                if (workers.getOrDefault(id, false)) {
                    out.add(new com.devhub.batch.api.dto.WatchlistDtos.WorkerWatch(
                            id, "ONLINE", "host-1", LocalDateTime.now(), null, null));
                }
            }
            return out;
        }
    }

    private static final String USER = "admin";

    private WatchlistService service(StubDao dao) {
        return new WatchlistService(dao);
    }

    @Test
    void pinTask_thanhCong_vaTraVeRowDayDu() {
        StubDao dao = new StubDao();
        dao.tasks.put(5L, true);
        WatchlistItem item = service(dao).add(USER, new AddWatchRequest("task", "5"));

        assertEquals("TASK", item.entityType());
        assertEquals("5", item.entityId());
        assertEquals(USER, item.username());
        assertNotNull(item.id());
    }

    @Test
    void entityTypeKhongHopLe_bao400() {
        ApiException e = assertThrows(ApiException.class,
                () -> service(new StubDao()).add(USER, new AddWatchRequest("job", "5")));
        assertEquals(400, e.getStatus());
        assertTrue(e.getMessage().contains("TASK"));
    }

    @Test
    void entityIdRong_bao400() {
        ApiException e = assertThrows(ApiException.class,
                () -> service(new StubDao()).add(USER, new AddWatchRequest("TASK", " ")));
        assertEquals(400, e.getStatus());
    }

    @Test
    void taskIdKhongPhaiSo_bao400() {
        ApiException e = assertThrows(ApiException.class,
                () -> service(new StubDao()).add(USER, new AddWatchRequest("TASK", "abc")));
        assertEquals(400, e.getStatus());
        assertTrue(e.getMessage().contains("numeric"));
    }

    @Test
    void pinTaskKhongTonTai_bao404() {
        ApiException e = assertThrows(ApiException.class,
                () -> service(new StubDao()).add(USER, new AddWatchRequest("TASK", "999")));
        assertEquals(404, e.getStatus());
        assertTrue(e.getMessage().contains("999"));
    }

    @Test
    void pinWorkerKhongTonTai_bao404() {
        ApiException e = assertThrows(ApiException.class,
                () -> service(new StubDao()).add(USER, new AddWatchRequest("WORKER", "ghost-node")));
        assertEquals(404, e.getStatus());
        assertTrue(e.getMessage().contains("ghost-node"));
    }

    @Test
    void pinTrung_idempotent_khongTaoRowMoi() {
        StubDao dao = new StubDao();
        dao.tasks.put(5L, true);
        WatchlistService svc = service(dao);

        WatchlistItem first = svc.add(USER, new AddWatchRequest("TASK", "5"));
        WatchlistItem second = svc.add(USER, new AddWatchRequest("task", "5")); // khác hoa thường vẫn gộp

        assertEquals(first.id(), second.id());
        assertEquals(1, dao.rows.size());
    }

    @Test
    void vuotGioiHan50Pin_bao409() {
        StubDao dao = new StubDao();
        for (long i = 1; i <= WatchlistDao.MAX_ITEMS_PER_USER; i++) dao.tasks.put(i, true);
        WatchlistService svc = service(dao);

        for (long i = 1; i <= WatchlistDao.MAX_ITEMS_PER_USER; i++) {
            svc.add(USER, new AddWatchRequest("TASK", String.valueOf(i)));
        }
        dao.tasks.put(51L, true);

        ApiException e = assertThrows(ApiException.class,
                () -> svc.add(USER, new AddWatchRequest("TASK", "51")));
        assertEquals(409, e.getStatus());
        assertEquals("WATCHLIST_LIMIT", e.getCode());
    }

    @Test
    void boPin_xoaDungRow_vaDemSoLuong() {
        StubDao dao = new StubDao();
        dao.tasks.put(5L, true);
        WatchlistService svc = service(dao);
        svc.add(USER, new AddWatchRequest("TASK", "5"));

        assertEquals(1, svc.remove(USER, "TASK", "5"));
        assertEquals(0, svc.remove(USER, "TASK", "5")); // idempotent delete
        assertTrue(dao.listFor(USER).isEmpty());
    }

    @Test
    void detail_gomNhomDungTaskVaWorker() {
        StubDao dao = new StubDao();
        dao.tasks.put(1L, true);
        dao.tasks.put(2L, true);
        dao.workers.put("batch-api-node", true);
        WatchlistService svc = service(dao);
        svc.add(USER, new AddWatchRequest("TASK", "1"));
        svc.add(USER, new AddWatchRequest("TASK", "2"));
        svc.add(USER, new AddWatchRequest("WORKER", "batch-api-node"));

        WatchlistDetail detail = svc.detail(USER);
        assertEquals(2, detail.tasks().size());
        assertEquals(1, detail.workers().size());
        assertEquals("batch-api-node", detail.workers().get(0).workerId());
        assertTrue(detail.missingTasks().isEmpty());
        assertTrue(detail.missingWorkers().isEmpty());
    }

    @Test
    void detail_taskDaXoa_baoMissingThayViImLang() {
        StubDao dao = new StubDao();
        dao.tasks.put(1L, true);
        dao.tasks.put(77L, true); // tồn tại lúc pin, giả lập xóa sau đó
        WatchlistService svc = service(dao);
        svc.add(USER, new AddWatchRequest("TASK", "1"));
        svc.add(USER, new AddWatchRequest("TASK", "77"));
        dao.tasks.put(77L, false);

        WatchlistDetail detail = svc.detail(USER);
        assertEquals(1, detail.tasks().size());
        assertEquals(List.of(77L), detail.missingTasks());
    }

    @Test
    void detail_workerDaDeregister_baoMissing() {
        StubDao dao = new StubDao();
        dao.workers.put("w-1", true);
        dao.workers.put("w-gone", true); // tồn tại lúc pin, giả lập deregister sau đó
        WatchlistService svc = service(dao);
        svc.add(USER, new AddWatchRequest("WORKER", "w-1"));
        svc.add(USER, new AddWatchRequest("WORKER", "w-gone"));
        dao.workers.put("w-gone", false);

        WatchlistDetail detail = svc.detail(USER);
        assertEquals(1, detail.workers().size());
        assertEquals(List.of("w-gone"), detail.missingWorkers());
    }

    @Test
    void haiUser_phanBietDungWatchlistCuaMinh() {
        StubDao dao = new StubDao();
        dao.tasks.put(1L, true);
        WatchlistService svc = service(dao);
        svc.add("admin", new AddWatchRequest("TASK", "1"));

        assertTrue(svc.list("viewer").isEmpty());
        assertEquals(1, svc.list("admin").size());
    }
}
