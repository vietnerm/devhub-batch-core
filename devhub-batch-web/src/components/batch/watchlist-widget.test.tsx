import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { WatchlistWidget } from "./watchlist-widget";
import type { WatchlistApi } from "@/hooks/use-watchlist";
import type { WatchlistDetail } from "@/lib/batch-types";
import { translate } from "@/lib/i18n";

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
        avgDurationMs: 1234,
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
    ],
    missingTasks: [],
    missingWorkers: [],
    generatedAt: "2026-12-02T10:00:00",
    ...overrides,
  };
}

function fakeApi(detail: WatchlistDetail | null, overrides: Partial<WatchlistApi> = {}): WatchlistApi {
  return {
    detail,
    loading: false,
    error: null,
    refresh: vi.fn(async () => undefined),
    isTaskWatched: (id: number) => detail?.tasks.some((t) => t.id === id) ?? false,
    isWorkerWatched: (id: string) => detail?.workers.some((w) => w.workerId === id) ?? false,
    addWatch: vi.fn(async () => undefined),
    removeWatch: vi.fn(async () => undefined),
    alerts: [],
    unreadAlerts: [],
    markRead: vi.fn(),
    t: (key, vars) => translate("vi", key, vars),
    ...overrides,
  } as WatchlistApi;
}

beforeEach(() => {
  vi.clearAllMocks();
  window.localStorage.clear();
});

afterEach(() => cleanup());

describe("WatchlistWidget — 'Theo dõi của tôi'", () => {
  it("render task + worker đã pin với sức khỏe gộp (trạng thái, % thành công, thời lượng TB)", () => {
    render(<WatchlistWidget watchlist={fakeApi(detailFixture())} onSelectTask={vi.fn()} />);

    expect(screen.getByText("Theo dõi của tôi")).toBeTruthy();
    expect(screen.getByText("sync-orders")).toBeTruthy();
    expect(screen.getByText("batch-api-node")).toBeTruthy();
    // 90% thành công + thời lượng TB từ runsWindow
    expect(screen.getByText(/90%/)).toBeTruthy();
    expect(screen.getByText(/1\.2s|1,234|1\.234|1234|TB/)).toBeTruthy();
    expect(screen.getByText(/Heartbeat/)).toBeTruthy();
  });

  it("bấm Unwatch trên task gọi removeWatch('TASK', id); worker gọi removeWatch('WORKER', workerId)", async () => {
    const removeWatch = vi.fn(async () => undefined);
    render(
      <WatchlistWidget watchlist={fakeApi(detailFixture(), { removeWatch })} onSelectTask={vi.fn()} />,
    );

    const buttons = screen.getAllByTitle("Bỏ theo dõi task này");
    fireEvent.click(buttons[0]);
    await waitFor(() => expect(removeWatch).toHaveBeenCalledWith("TASK", "5"));

    const workerButtons = screen.getAllByTitle("Bỏ theo dõi worker này");
    fireEvent.click(workerButtons[0]);
    await waitFor(() => expect(removeWatch).toHaveBeenCalledWith("WORKER", "batch-api-node"));
  });

  it("bấm tên task gọi onSelectTask với đúng id", () => {
    const onSelectTask = vi.fn();
    render(<WatchlistWidget watchlist={fakeApi(detailFixture())} onSelectTask={onSelectTask} />);
    fireEvent.click(screen.getByText("sync-orders"));
    expect(onSelectTask).toHaveBeenCalledWith(5);
  });

  it("empty state: hướng dẫn pin thay vì khoảng trắng vô hồn", () => {
    render(
      <WatchlistWidget
        watchlist={fakeApi({
          tasks: [], workers: [], missingTasks: [], missingWorkers: [],
          generatedAt: "2026-12-02T10:00:00",
        })}
        onSelectTask={vi.fn()}
      />,
    );
    expect(screen.getByText("Chưa có gì trong danh sách theo dõi")).toBeTruthy();
    expect(screen.getByText(/Bấm icon ghim/)).toBeTruthy();
  });

  it("pin thiếu entity báo rõ (task đã xóa / worker deregister) + nút gỡ hoạt động", async () => {
    const removeWatch = vi.fn(async () => undefined);
    render(
      <WatchlistWidget
        watchlist={fakeApi(detailFixture({ missingTasks: [77], missingWorkers: ["w-gone"] }), { removeWatch })}
        onSelectTask={vi.fn()}
      />,
    );
    expect(screen.getByText("Task #77 không còn tồn tại")).toBeTruthy();
    expect(screen.getByText("Worker w-gone đã deregister")).toBeTruthy();

    fireEvent.click(screen.getAllByTitle("Gỡ khỏi danh sách")[0]);
    await waitFor(() => expect(removeWatch).toHaveBeenCalledWith("TASK", "77"));
  });

  it("task ở trạng thái lỗi hiển thị cảnh báo đỏ trong widget", () => {
    const fixture = detailFixture();
    fixture.tasks[0].status = "ERROR";
    render(<WatchlistWidget watchlist={fakeApi(fixture)} onSelectTask={vi.fn()} />);
    expect(screen.getByText(/Task đang ở trạng thái lỗi/)).toBeTruthy();
  });

  it("error state (API fail): báo lỗi thay vì bảng rỗng", () => {
    render(
      <WatchlistWidget
        watchlist={fakeApi(null, { error: new Error("network down") })}
        onSelectTask={vi.fn()}
      />,
    );
    expect(screen.getByText("Không tải được danh sách theo dõi")).toBeTruthy();
  });
});
