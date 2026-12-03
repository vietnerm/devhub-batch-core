import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { deriveAlerts, useWatchlist } from "./use-watchlist";
import type { WatchlistDetail } from "@/lib/batch-types";

/* --- Mocks ---------------------------------------------------------------- */
const apiMock = vi.hoisted(() => vi.fn());
vi.mock("@/lib/batch-api", () => ({ api: apiMock }));

const toastMock = vi.hoisted(() => ({ warning: vi.fn(), success: vi.fn(), error: vi.fn() }));
vi.mock("sonner", () => ({ toast: toastMock }));

/* --- Fixtures -------------------------------------------------------------- */
function detailFixture(overrides: Partial<WatchlistDetail> = {}): WatchlistDetail {
  return {
    tasks: [
      {
        id: 5,
        taskName: "sync-orders",
        status: "SCHEDULED",
        workerId: null,
        lastRunAt: "2026-12-01T03:00:00",
        nextRunAt: "2026-12-02T03:00:00",
        runsWindow: 10,
        successWindow: 9,
        successRatePct: 90,
        avgDurationMs: 1200,
      },
      {
        id: 8,
        taskName: "load-warehouse",
        status: "ERROR",
        workerId: "batch-api-node",
        lastRunAt: "2026-12-02T09:30:00",
        nextRunAt: null,
        runsWindow: 10,
        successWindow: 3,
        successRatePct: 30,
        avgDurationMs: 4000,
      },
    ],
    workers: [
      {
        workerId: "batch-api-node",
        status: "ONLINE",
        machineName: "host-1",
        lastHeartbeatAt: "2026-12-02T10:00:00",
        currentTaskId: null,
        currentTaskName: null,
      },
      {
        workerId: "edge-worker-2",
        status: "STALE",
        machineName: "host-2",
        lastHeartbeatAt: "2026-12-02T08:00:00",
        currentTaskId: null,
        currentTaskName: null,
      },
    ],
    missingTasks: [],
    missingWorkers: [],
    generatedAt: "2026-12-02T10:00:00",
    ...overrides,
  };
}

beforeEach(() => {
  vi.clearAllMocks();
  window.localStorage.clear();
});

// RTL không tự cleanup khi vitest chạy không dùng globals — hook tồn đọng
// qua các test sẽ nhân bản fetch/toast (pattern từ use-job-prefill.test).
afterEach(() => cleanup());

describe("deriveAlerts — derive cảnh báo in-app từ snapshot watchlist", () => {
  it("task ERROR/TIMEOUT/DEAD và worker STALE/OFFLINE → alert; task khỏe mạnh không alert", () => {
    const alerts = deriveAlerts(detailFixture());
    expect(alerts).toHaveLength(2);

    const taskAlert = alerts.find((a) => a.kind === "TASK_DOWN");
    expect(taskAlert?.entityId).toBe("8");
    expect(taskAlert?.titleVars).toEqual({ name: "load-warehouse" });
    expect(taskAlert?.descVars?.status).toBe("ERROR");

    const workerAlert = alerts.find((a) => a.kind === "WORKER_DOWN");
    expect(workerAlert?.entityId).toBe("edge-worker-2");
    expect(workerAlert?.descVars?.status).toBe("STALE");
  });

  it("key gồm trạng thái + mốc thời gian: fail lần MỚI (lastRunAt mới) tạo key mới", () => {
    const first = deriveAlerts(detailFixture());
    const afterNewFailure = deriveAlerts(
      detailFixture({
        tasks: detailFixture().tasks.map((t) =>
          t.id === 8 ? { ...t, lastRunAt: "2026-12-02T11:00:00" } : t,
        ),
      }),
    );
    expect(afterNewFailure.find((a) => a.kind === "TASK_DOWN")!.key)
      .not.toBe(first.find((a) => a.kind === "TASK_DOWN")!.key);
  });

  it("pin thiếu entity → MISSING alert thay vì âm thầm bỏ qua", () => {
    const alerts = deriveAlerts(
      detailFixture({ missingTasks: [77], missingWorkers: ["w-gone"] }),
    );
    expect(alerts.filter((a) => a.kind === "MISSING_TASK").map((a) => a.entityId)).toEqual(["77"]);
    expect(alerts.filter((a) => a.kind === "MISSING_WORKER").map((a) => a.entityId)).toEqual(["w-gone"]);
  });

  it("detail null → không alert", () => {
    expect(deriveAlerts(null)).toEqual([]);
  });
});

describe("useWatchlist — data + mutations + đọc/chưa đọc", () => {
  it("nạp detail, xuất watch state và alert chưa đọc; markRead xóa badge", async () => {
    apiMock.mockResolvedValue(detailFixture());

    const { result } = renderHook(() => useWatchlist(true));

    await waitFor(() => expect(result.current.detail).not.toBeNull());
    expect(apiMock).toHaveBeenCalledWith("/api/watchlist/detail");
    expect(result.current.isTaskWatched(5)).toBe(true);
    expect(result.current.isTaskWatched(99)).toBe(false);
    expect(result.current.isWorkerWatched("batch-api-node")).toBe(true);
    expect(result.current.isWorkerWatched("ghost")).toBe(false);

    // 2 alert (task ERROR + worker STALE), chưa đọc hết
    expect(result.current.alerts).toHaveLength(2);
    expect(result.current.unreadAlerts).toHaveLength(2);

    act(() => result.current.markRead());
    expect(result.current.unreadAlerts).toHaveLength(0);
    expect(window.localStorage.getItem("devhub-batch.watch-alerts.read")).toContain("TASK_DOWN:8");
  });

  it("addWatch POST rồi refresh; removeWatch DELETE với query params đúng", async () => {
    apiMock.mockResolvedValue(detailFixture());
    const { result } = renderHook(() => useWatchlist(true));
    await waitFor(() => expect(result.current.detail).not.toBeNull());

    apiMock.mockClear();
    apiMock.mockResolvedValue(detailFixture());

    await act(async () => {
      await result.current.addWatch("TASK", "12");
    });
    expect(apiMock).toHaveBeenNthCalledWith(1, "/api/watchlist", {
      method: "POST",
      body: JSON.stringify({ entityType: "TASK", entityId: "12" }),
    });

    await act(async () => {
      await result.current.removeWatch("WORKER", "batch api node");
    });
    // refresh() của hook cũng gọi lại /api/watchlist/detail — chỉ assert đúng
    // cặp (url, init) của DELETE chứ không theo thứ tự tuyệt đối.
    expect(apiMock).toHaveBeenCalledWith(
      `/api/watchlist?entityType=${encodeURIComponent("WORKER")}&entityId=${encodeURIComponent("batch api node")}`,
      { method: "DELETE" },
    );
    expect(apiMock).toHaveBeenCalledWith("/api/watchlist", {
      method: "POST",
      body: JSON.stringify({ entityType: "TASK", entityId: "12" }),
    });
  });

  it("disabled (chưa đăng nhập): không fetch, không alert", async () => {
    apiMock.mockResolvedValue(detailFixture());
    const { result } = renderHook(() => useWatchlist(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(apiMock).not.toHaveBeenCalled();
    expect(result.current.alerts).toEqual([]);
    expect(result.current.detail).toBeNull();
  });

  it("alert MỚI xuất hiện sau lần load đầu → toast đúng một lần per key", async () => {
    apiMock.mockResolvedValue(detailFixture());
    const { result, rerender } = renderHook(() => useWatchlist(true));
    await waitFor(() => expect(result.current.detail).not.toBeNull());
    expect(toastMock.warning).not.toHaveBeenCalled();

    // Polling tick mới trả về thêm task DEAD → alert mới phải được toast.
    const nextDetail = detailFixture({
      tasks: [
        ...detailFixture().tasks,
        {
          id: 9,
          taskName: "demo-flake",
          status: "DEAD",
          workerId: null,
          lastRunAt: "2026-12-02T09:45:00",
          nextRunAt: null,
          runsWindow: 10,
          successWindow: 1,
          successRatePct: 10,
          avgDurationMs: null,
        },
      ],
    });
    apiMock.mockResolvedValue(nextDetail);
    await act(async () => {
      await result.current.refresh();
    });
    rerender();
    await waitFor(() => expect(toastMock.warning).toHaveBeenCalledTimes(1));

    // Polling tiếp theo cùng snapshot → KHÔNG re-toast.
    apiMock.mockResolvedValue(nextDetail);
    await act(async () => {
      await result.current.refresh();
    });
    rerender();
    expect(toastMock.warning).toHaveBeenCalledTimes(1);
  });
});
