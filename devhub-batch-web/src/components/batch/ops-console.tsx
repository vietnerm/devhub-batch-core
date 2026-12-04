"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  AlertTriangle,
  CheckCircle2,
  Eye,
  Hourglass,
  LayoutGrid,
  Plus,
  RotateCw,
  Server,
  Wifi,
  WifiOff,
  Zap,
} from "lucide-react";
import { cn } from "@/lib/utils";
import { api } from "@/lib/batch-api";
import { useBatchPolling } from "@/hooks/use-batch-polling";
import { useJobPrefill } from "@/hooks/use-job-prefill";
import { useRunTracking, deriveRunPhase, type RunTrackingState } from "@/hooks/use-run-tracking";
import { useWatchlist } from "@/hooks/use-watchlist";
import { onBatchEvent, reconnectNow } from "@/lib/batch-events";
import type { SocketStatus } from "@/lib/batch-events";
import type { StatsSummary, TaskDetail, TaskDto, TriggerResponse, WorkerDto } from "@/lib/batch-types";
import { statusToken } from "@/lib/status-token";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Sheet, SheetContent, SheetHeader, SheetTitle } from "@/components/ui/sheet";
import { toast } from "sonner";
import { JobBoard } from "./job-board";
import { WorkerMonitor } from "./worker-monitor";
import { JobInspector } from "./job-inspector";
import { RunDialog } from "./run-dialog";
import { TaskFormDialog } from "./task-form-dialog";
import { WatchlistWidget } from "./watchlist-widget";
import { NotificationBell } from "./notification-bell";
import type { TaskAction } from "./task-card";

type OpsConsoleProps = {
  isAdmin: boolean;
  socketStatus: SocketStatus;
};

const SOCKET_PILL: Record<SocketStatus, { label: string; className: string }> = {
  connected: { label: "Realtime live", className: "border-emerald-200 bg-emerald-50 text-emerald-700" },
  connecting: { label: "Đang kết nối...", className: "border-amber-200 bg-amber-50 text-amber-700" },
  offline: { label: "Đang dự phòng bằng polling", className: "border-stone-300 bg-stone-100 text-stone-600" },
};

function useIsDesktop() {
  const [isDesktop, setIsDesktop] = useState(true);
  useEffect(() => {
    const query = window.matchMedia("(min-width: 1280px)");
    const update = () => setIsDesktop(query.matches);
    update();
    query.addEventListener("change", update);
    return () => query.removeEventListener("change", update);
  }, []);
  return isDesktop;
}

export function OpsConsole({ isAdmin, socketStatus }: OpsConsoleProps) {
  const isDesktop = useIsDesktop();
  const [queryInput, setQueryInput] = useState("");
  const [q, setQ] = useState("");
  const [status, setStatus] = useState("ALL");
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [newJobOpen, setNewJobOpen] = useState(false);
  const [editTaskId, setEditTaskId] = useState<number | null>(null);
  const [runTaskId, setRunTaskId] = useState<number | null>(null);
  const [acting, setActing] = useState(false);
  const [armedDeleteId, setArmedDeleteId] = useState<number | null>(null);
  const [refreshTick, setRefreshTick] = useState(0);
  const [highlightLogId, setHighlightLogId] = useState<number | null>(null);
  const [mobileInspectorOpen, setMobileInspectorOpen] = useState(false);
  const { tracked, beginTracking, stopTracking } = useRunTracking();
  const runDoneToasted = useRef<string | null>(null);

  /* --- Watchlist ("Theo dõi của tôi") + alert in-app ----------------------
   * Pin task/worker cho widget dashboard; alert derive phía client từ
   * snapshot (task lỗi, worker mất heartbeat, pin thiếu entity) — bell +
   * toast chỉ bắn cho cảnh báo MỚI sau lần load đầu (useWatchlist). */
  const watchlist = useWatchlist(true);
  const wt = watchlist.t;

  const toggleTaskWatch = useCallback(
    async (task: TaskDto) => {
      const type = "TASK" as const;
      const entityId = String(task.id);
      if (watchlist.isTaskWatched(task.id)) {
        try {
          await watchlist.removeWatch(type, entityId);
          toast.success(wt("toast.watchRemoved"), { description: task.taskName });
        } catch (e) {
          toast.error(wt("toast.watchRemoveFailed"), {
            description: e instanceof Error ? e.message : task.taskName,
          });
        }
      } else {
        try {
          await watchlist.addWatch(type, entityId);
          toast.success(wt("toast.watchAdded"), { description: wt("toast.watchAdded.desc") });
        } catch (e) {
          toast.error(wt("toast.watchAddFailed"), {
            description: e instanceof Error ? e.message : task.taskName,
          });
        }
      }
    },
    [watchlist, wt],
  );

  const toggleWorkerWatch = useCallback(
    async (worker: WorkerDto) => {
      const type = "WORKER" as const;
      const entityId = worker.workerId;
      if (watchlist.isWorkerWatched(worker.workerId)) {
        try {
          await watchlist.removeWatch(type, entityId);
          toast.success(wt("toast.watchRemoved"), { description: worker.workerId });
        } catch (e) {
          toast.error(wt("toast.watchRemoveFailed"), {
            description: e instanceof Error ? e.message : worker.workerId,
          });
        }
      } else {
        try {
          await watchlist.addWatch(type, entityId);
          toast.success(wt("toast.watchAdded"), { description: wt("toast.watchAdded.desc") });
        } catch (e) {
          toast.error(wt("toast.watchAddFailed"), {
            description: e instanceof Error ? e.message : worker.workerId,
          });
        }
      }
    },
    [watchlist, wt],
  );

  /* --- "Lên lịch cho job này" từ trang Danh mục Job (?job=<FQN>) ----------
   * Reactive qua useSearchParams (useJobPrefill): CTA client-side từ /jobs,
   * mở link trực tiếp hay đăng nhập sau khi mở link đều mở form đúng một
   * lần với prefill từ /api/jobs/catalog; FQN lạ báo lỗi thay vì bỏ qua.
   */
  const { prefill, dismissPrefill } = useJobPrefill(isAdmin);

  // Debounce the search box into the actual query param (300ms).
  useEffect(() => {
    const t = setTimeout(() => setQ(queryInput.trim()), 300);
    return () => clearTimeout(t);
  }, [queryInput]);

  const taskParams = useMemo(() => {
    const params = new URLSearchParams({ size: "100" });
    if (q) params.set("q", q);
    if (status !== "ALL") params.set("status", status);
    return params.toString();
  }, [q, status]);

  const tasks = useBatchPolling<{ items: TaskDto[]; total: number }>(
    () => api(`/api/tasks?${taskParams}`),
    5000,
  );
  const stats = useBatchPolling<StatsSummary>(() => api("/api/stats/summary"), 5000);
  const workers = useBatchPolling<WorkerDto[]>(() => api("/api/workers"), 5000);
  const detail = useBatchPolling<TaskDetail | null>(
    () => (selectedId === null ? Promise.resolve(null) : api(`/api/tasks/${selectedId}`)),
    5000,
  );

  // The board's "Updated hh:mm:ss" stamp comes from tasks.updatedAt, set by
  // the polling hook's fetch callback (no setState-in-effect here).

  const refreshAll = useCallback(() => {
    void tasks.refresh();
    void stats.refresh();
    void workers.refresh();
    void detail.refresh();
    setRefreshTick((t) => t + 1);
  }, [tasks, stats, workers, detail]);

  const refreshRef = useRef(refreshAll);
  useEffect(() => {
    refreshRef.current = refreshAll;
  }, [refreshAll]);

  // WebSocket events → instant refresh of every panel (polling stays as net).
  useEffect(
    () =>
      onBatchEvent((event) => {
        if (event.type === "task_removed" && selectedId !== null && (event.payload as { id?: number })?.id === selectedId) {
          setSelectedId(null);
        }
        refreshRef.current();
      }),
    [selectedId],
  );

  /* --- run-request tracking: phase derived from polling + WS refreshed data --- */
  const trackedPhase: RunTrackingState | null = useMemo(() => {
    if (!tracked) return null;
    const current = detail.data;
    if (!current || current.task.id !== tracked.taskId) {
      return { ...tracked, phase: "requested", workerId: null, log: null };
    }
    return deriveRunPhase(tracked, current.task, current.recentLogs ?? []);
  }, [tracked, detail.data]);

  // While a run request is in flight, poll the tracked task faster (2s).
  const detailInterval = trackedPhase && (trackedPhase.phase === "requested" || trackedPhase.phase === "running") ? 2000 : 5000;
  useEffect(() => {
    if (!trackedPhase) return;
    // One-shot toast when the tracked run reaches a terminal log.
    if (trackedPhase.phase === "done" && runDoneToasted.current !== trackedPhase.runId) {
      runDoneToasted.current = trackedPhase.runId;
      const log = trackedPhase.log!;
      const token = statusToken(log.status);
      const failed = log.status !== "SUCCESS";
      if (failed) {
        toast.error(`Lần chạy ${token.label} — ${log.errorMessage?.slice(0, 140) ?? "(không có thông báo lỗi)"}`, {
          description: `Thời lượng ${log.durationMs ?? 0}ms · worker ${log.workerId ?? "—"} · mở inspector để xem log lần chạy này`,
          duration: 8000,
        });
      } else {
        toast.success(`Lần chạy ${token.label}`, {
          description: `Thời lượng ${log.durationMs ?? 0}ms · worker ${log.workerId ?? "—"}`,
        });
      }
    }
  }, [trackedPhase]);

  const s = stats.data;
  const statCards = s
    ? [
        { icon: <LayoutGrid className="h-4 w-4" />, label: "Tổng số job", value: Object.values(s.tasksByStatus).reduce((a, b) => a + b, 0), iconBg: "bg-sky-50 text-sky-600", border: "border-l-sky-500" },
        { icon: <Zap className="h-4 w-4" />, label: "Đang chạy", value: s.runningNow, iconBg: "bg-cyan-50 text-cyan-600", border: "border-l-cyan-500" },
        { icon: <CheckCircle2 className="h-4 w-4" />, label: "Đã lên lịch", value: s.tasksByStatus["SCHEDULED"] ?? 0, iconBg: "bg-teal-50 text-teal-600", border: "border-l-teal-500" },
        { icon: <Hourglass className="h-4 w-4" />, label: "Tạm dừng / chờ xử lý", value: (s.tasksByStatus["PAUSED"] ?? 0) + (s.tasksByStatus["STOPPED"] ?? 0), iconBg: "bg-stone-100 text-stone-600", border: "border-l-stone-400" },
        { icon: <AlertTriangle className="h-4 w-4" />, label: "Lỗi / quá hạn / DEAD", value: (s.tasksByStatus["ERROR"] ?? 0) + (s.tasksByStatus["TIMEOUT"] ?? 0) + (s.tasksByStatus["DEAD"] ?? 0), iconBg: "bg-red-50 text-red-600", border: "border-l-red-500" },
        { icon: <Server className="h-4 w-4" />, label: "Worker online", value: s.workersOnline, iconBg: "bg-violet-50 text-violet-600", border: "border-l-violet-500", chip: s.workersOnline > 0 ? "ONLINE" : undefined },
      ]
    : [];

  const selectTask = useCallback(
    (task: TaskDto) => {
      setSelectedId(task.id);
      if (!isDesktop) setMobileInspectorOpen(true);
    },
    [isDesktop],
  );

  // Widget watchlist chỉ có task id — chọn theo id (detail poll sẽ nạp).
  const selectTaskById = useCallback(
    (id: number) => {
      setSelectedId(id);
      if (!isDesktop) setMobileInspectorOpen(true);
    },
    [isDesktop],
  );

  // --- "Task biến mất khỏi board" giải thích -------------------------------
  // The inspector keeps polling the selected task by id, so a state change is
  // visible even when the status filter removes the card from the board. Track
  // the previous status so the banner can say exactly what happened.
  const selectedTask = useMemo(
    () =>
      detail.data?.task ?? tasks.data?.items.find((t) => t.id === selectedId) ?? null,
    [detail.data, tasks.data, selectedId],
  );
  const previousStatusRef = useRef<string | null>(null);
  const [statusTransition, setStatusTransition] = useState<{ from: string; to: string } | null>(null);
  useEffect(() => {
    const current = selectedTask?.status ?? null;
    const previous = previousStatusRef.current;
    previousStatusRef.current = current;
    if (current && previous && current !== previous) {
      setStatusTransition({ from: previous, to: current });
    }
  }, [selectedTask?.status]);
  const filterHidesSelected =
    status !== "ALL" && selectedTask != null && selectedTask.status !== status;

  const runAction = useCallback(
    async (action: TaskAction, task: TaskDto | null) => {
      if (!task) return;
      // Run/Edit open their own dialogs — the request is only sent on confirm.
      if (action === "run") {
        setRunTaskId(task.id);
        return;
      }
      if (action === "edit") {
        setEditTaskId(task.id);
        return;
      }
      setActing(true);
      try {
        if (action === "delete") {
          await api(`/api/tasks/${task.id}`, { method: "DELETE" });
          toast.success(`Đã xóa task ${task.taskName}`);
          if (selectedId === task.id) setSelectedId(null);
        } else if (action === "pause") {
          await api(`/api/tasks/${task.id}/pause`, { method: "POST" });
          toast.success("Đã tạm dừng — lịch không chạy cho tới khi Tiếp tục", {
            description: "Sửa lịch/cấu hình giờ được cho phép ở trạng thái tạm dừng.",
          });
        } else if (action === "resume") {
          await api(`/api/tasks/${task.id}/resume`, { method: "POST" });
          toast.success("Đã tiếp tục — scheduler tính lại lần chạy kế tiếp theo lịch hiện tại");
        } else if (action === "reactivate") {
          await api(`/api/tasks/${task.id}/reactivate`, { method: "POST" });
          toast.success("Đã kích hoạt lại lịch — task quay về SCHEDULED với lần chạy kế tiếp được tính lại");
        }
        refreshRef.current();
      } catch (e) {
        toast.error(e instanceof Error ? e.message : "Thao tác thất bại");
      } finally {
        setActing(false);
        setArmedDeleteId(null);
      }
    },
    [selectedId],
  );

  const onRunAccepted = useCallback(
    (response: TriggerResponse) => {
      beginTracking(response);
      runDoneToasted.current = null;
      setRunTaskId(null);
      setSelectedId(response.taskId);
      setHighlightLogId(null);
      toast.success("Đã nhận yêu cầu chạy — đang chờ scheduler", {
        description: `Run ${response.runId} · gửi lúc ${new Date().toLocaleTimeString("vi-VN", { hour12: false })}. Inspector sẽ theo dõi yêu cầu này tới khi có kết quả.`,
        duration: 6000,
      });
      refreshRef.current();
    },
    [beginTracking],
  );

  const openEditTask = editTaskId !== null
    ? tasks.data?.items.find((t) => t.id === editTaskId)
      ?? (detail.data?.task.id === editTaskId ? detail.data.task : null)
    : null;
  const openRunTask = runTaskId !== null
    ? tasks.data?.items.find((t) => t.id === runTaskId)
      ?? (detail.data?.task.id === runTaskId ? detail.data.task : null)
    : null;

  const pill = SOCKET_PILL[socketStatus];

  const inspector = (
    <JobInspector
      detail={detail.data}
      loading={detail.loading}
      isAdmin={isAdmin}
      acting={acting}
      armedDelete={armedDeleteId !== null && armedDeleteId === selectedId}
      refreshTick={refreshTick}
      tracked={trackedPhase}
      highlightLogId={highlightLogId}
      watched={selectedId !== null ? watchlist.isTaskWatched(selectedId) : undefined}
      onToggleWatch={() => {
        const task = detail.data?.task ?? null;
        if (task) void toggleTaskWatch(task);
      }}
      onClose={() => {
        setSelectedId(null);
        setMobileInspectorOpen(false);
      }}
      onAction={(action) => {
        const task = detail.data?.task ?? null;
        if (action === "delete") setArmedDeleteId(task?.id ?? null);
        void runAction(action, task);
      }}
      onEdit={() => {
        const task = detail.data?.task ?? null;
        if (task) setEditTaskId(task.id);
      }}
      onDismissTracking={stopTracking}
    />
  );

  return (
    <div className="mx-auto w-full max-w-[1600px] px-4 py-6 md:px-8">
      {/* Header */}
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-stone-900">
            Job activity &amp; operations
          </h1>
          <p className="mt-1 text-sm text-muted-foreground">
            Điều phối, theo dõi và xử lý các tác vụ tự động trên các scheduler worker.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <Badge variant="outline" className={cn("gap-1.5 font-normal", pill.className)}>
            <span
              title={
                socketStatus === "connected"
                  ? "WebSocket realtime: connected — sự kiện trạng thái đẩy tức thì"
                  : "WebSocket mất kết nối — đang dự phòng bằng polling 5s"
              }
              className="inline-flex items-center gap-1.5"
            >
              {socketStatus === "connected" ? (
                <Wifi className="h-3 w-3" />
              ) : (
                <WifiOff className="h-3 w-3" />
              )}
              {pill.label}
            </span>
          </Badge>
          <NotificationBell
            alerts={watchlist.alerts}
            unreadAlerts={watchlist.unreadAlerts}
            onMarkRead={watchlist.markRead}
            t={watchlist.t}
          />
          <Button
            variant="outline"
            className="h-9 gap-2 rounded-xl"
            onClick={() => refreshRef.current()}
          >
            <RotateCw className="h-3.5 w-3.5" /> Làm mới
          </Button>
          <Button
            className="h-9 gap-2 rounded-xl bg-blue-600 hover:bg-blue-700"
            disabled={!isAdmin}
            title={isAdmin ? "Tạo job mới" : "Cần quyền ADMIN để thao tác"}
            onClick={() => setNewJobOpen(true)}
          >
            <Plus className="h-4 w-4" /> Tạo job
          </Button>
        </div>
      </div>

      {/* Realtime fallback banner (only when WS is down; no repeated toasts) */}
      {socketStatus === "offline" && (
        <div className="mt-4 flex flex-wrap items-center gap-2 rounded-xl border border-stone-200 bg-stone-50 px-3 py-2 text-xs text-stone-600">
          <WifiOff className="h-3.5 w-3.5 text-stone-400" />
          <span>
            Realtime mất kết nối — dữ liệu vẫn tự cập nhật bằng polling 5s. Sự kiện trạng thái có thể trễ tối đa một chu kỳ.
          </span>
          <button
            type="button"
            onClick={() => reconnectNow()}
            className="ml-auto inline-flex items-center gap-1.5 rounded-lg border border-stone-300 bg-white px-2.5 py-1 font-medium text-stone-700 transition hover:bg-stone-100"
          >
            <RotateCw className="h-3 w-3" /> Thử kết nối lại
          </button>
        </div>
      )}

      {/* Stats bar */}
      <div className="mt-5 grid grid-cols-2 gap-3 sm:grid-cols-3 xl:grid-cols-6">
        {s ? (
          statCards.map((card) => (
            <div
              key={card.label}
              className={cn(
                "flex items-center gap-3 rounded-xl border border-stone-200/80 border-l-4 bg-white px-4 py-3 shadow-sm",
                card.border,
              )}
            >
              <div
                className={cn(
                  "flex h-9 w-9 shrink-0 items-center justify-center rounded-xl",
                  card.iconBg,
                )}
              >
                {card.icon}
              </div>
              <div className="min-w-0">
                <div className="flex items-center gap-1.5">
                  <p className="text-xl font-semibold leading-none tabular-nums text-stone-900">
                    {card.value}
                  </p>
                  {card.chip && (
                    <span className="rounded-md border border-emerald-200 bg-emerald-50 px-1.5 py-0.5 text-[10px] font-semibold text-emerald-700">
                      {card.chip}
                    </span>
                  )}
                </div>
                <p className="mt-1 truncate text-xs text-muted-foreground">{card.label}</p>
              </div>
            </div>
          ))
        ) : (
          Array.from({ length: 6 }).map((_, i) => (
            <div key={i} className="flex items-center gap-3 rounded-xl border border-stone-200/80 bg-white px-4 py-3">
              <div className="h-9 w-9 shrink-0 rounded-xl bg-stone-100 animate-pulse" />
              <div className="h-4 w-14 rounded bg-stone-100 animate-pulse" />
            </div>
          ))
        )}
      </div>

      {/* Selected task left the current filter — explain, never hide silently */}
      {filterHidesSelected && selectedTask && (
        <div className="mt-4 flex flex-wrap items-center gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2.5 text-xs text-amber-800">
          <Eye className="h-3.5 w-3.5 shrink-0 text-amber-600" />
          <span>
            Task <b>#{selectedTask.id} {selectedTask.taskName}</b>
            {statusTransition && statusTransition.to === selectedTask.status && (
              <> đã chuyển từ <b>{statusToken(statusTransition.from).label}</b> sang{' '}</>
            )}
            hiện ở trạng thái <b>{statusToken(selectedTask.status).label}</b> ({selectedTask.status})
            {' '}
            — không khớp bộ lọc đang chọn (<b>{statusToken(status).label}</b>), nên card không còn xuất hiện trên board.
            Inspector bên vẫn tiếp tục theo dõi task này.
          </span>
          <button
            type="button"
            onClick={() => setStatus("ALL")}
            className="ml-auto inline-flex items-center gap-1.5 rounded-lg border border-amber-300 bg-white px-2.5 py-1 font-medium text-amber-800 transition hover:bg-amber-100"
          >
            <Eye className="h-3 w-3" /> Bỏ lọc để xem task vừa cập nhật
          </button>
        </div>
      )}

      {/* Board + right column */}
      <div className="mt-5 grid gap-4 xl:grid-cols-[minmax(0,1fr)_360px]">
        <JobBoard
          tasks={tasks.data?.items ?? []}
          loading={tasks.loading}
          error={tasks.error}
          onRetry={() => {
            void tasks.refresh();
            void stats.refresh();
            void workers.refresh();
          }}
          updatedAt={tasks.updatedAt}
          q={queryInput}
          onQueryChange={setQueryInput}
          status={status}
          onStatusChange={setStatus}
          isAdmin={isAdmin}
          selectedId={selectedId}
          onSelect={selectTask}
          onAction={(action, task) => {
            if (action === "delete") setArmedDeleteId(task.id);
            void runAction(action, task);
          }}
          isTaskWatched={watchlist.isTaskWatched}
          onToggleWatch={(task) => void toggleTaskWatch(task)}
        />

        <div className="hidden xl:block xl:sticky xl:top-20 xl:max-h-[calc(100vh-6rem)] xl:self-start xl:space-y-4 xl:overflow-y-auto xl:pr-1">
          <WatchlistWidget watchlist={watchlist} onSelectTask={selectTaskById} />
          <WorkerMonitor
            workers={workers.data ?? []}
            loading={workers.loading}
            isWorkerWatched={watchlist.isWorkerWatched}
            onToggleWatch={(worker) => void toggleWorkerWatch(worker)}
          />
          {inspector}
        </div>
      </div>

      {/* Mobile/tablet: worker summary below the board */}
      <div className="mt-4 xl:hidden space-y-4">
        <WatchlistWidget watchlist={watchlist} onSelectTask={selectTaskById} />
        <WorkerMonitor
          workers={workers.data ?? []}
          loading={workers.loading}
          isWorkerWatched={watchlist.isWorkerWatched}
          onToggleWatch={(worker) => void toggleWorkerWatch(worker)}
        />
      </div>

      {/* Mobile/tablet inspector: slide-over panel (keeps the selected task). */}
      {!isDesktop && (
        <Sheet
          open={mobileInspectorOpen && selectedId !== null}
          onOpenChange={(open) => {
            setMobileInspectorOpen(open);
            if (!open) setSelectedId(null);
          }}
        >
          <SheetContent side="right" className="w-full overflow-y-auto p-0 sm:max-w-md">
            <SheetHeader className="sr-only">
              <SheetTitle>Job inspector</SheetTitle>
            </SheetHeader>
            <div className="p-4">{inspector}</div>
          </SheetContent>
        </Sheet>
      )}

      {/* Create dialog (shared form) */}
      <TaskFormDialog
        open={newJobOpen || prefill !== null}
        onOpenChange={(open) => {
          setNewJobOpen(open);
          if (!open) dismissPrefill();
          if (open) setEditTaskId(null);
        }}
        task={null}
        prefill={prefill}
        isAdmin={isAdmin}
        onSaved={() => refreshRef.current()}
        onPauseTask={async (task) => {
          await runAction("pause", task);
        }}
      />

      {/* Edit dialog (shared form, task loaded) */}
      {openEditTask !== null && (
        <TaskFormDialog
          open
          onOpenChange={(open) => {
            if (!open) setEditTaskId(null);
          }}
          task={openEditTask}
          isAdmin={isAdmin}
          onSaved={() => {
            setEditTaskId(null);
            refreshRef.current();
          }}
          onPauseTask={async (task) => {
            await runAction("pause", task);
          }}
        />
      )}

      {/* Run dialog: defaults + per-run override + effective preview */}
      {openRunTask !== null && (
        <RunDialog
          open
          task={openRunTask}
          onOpenChange={(open) => {
            if (!open) setRunTaskId(null);
          }}
          onAccepted={onRunAccepted}
        />
      )}
    </div>
  );
}
