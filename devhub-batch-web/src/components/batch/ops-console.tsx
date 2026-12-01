"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  AlertTriangle,
  CheckCircle2,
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
import { onBatchEvent } from "@/lib/batch-events";
import type { SocketStatus } from "@/lib/batch-events";
import type { StatsSummary, TaskDetail, TaskDto, WorkerDto } from "@/lib/batch-types";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { toast } from "sonner";
import { JobBoard } from "./job-board";
import { WorkerMonitor } from "./worker-monitor";
import { JobInspector } from "./job-inspector";
import { NewTaskDialog } from "./new-task-dialog";
import type { TaskAction } from "./task-card";

type OpsConsoleProps = {
  isAdmin: boolean;
  socketStatus: SocketStatus;
};

const SOCKET_PILL: Record<SocketStatus, { label: string; className: string }> = {
  connected: { label: "Realtime live", className: "border-emerald-200 bg-emerald-50 text-emerald-700" },
  connecting: { label: "Đang kết nối...", className: "border-amber-200 bg-amber-50 text-amber-700" },
  offline: { label: "Polling 5s", className: "border-stone-300 bg-stone-100 text-stone-600" },
};

export function OpsConsole({ isAdmin, socketStatus }: OpsConsoleProps) {
  const [queryInput, setQueryInput] = useState("");
  const [q, setQ] = useState("");
  const [status, setStatus] = useState("ALL");
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [newJobOpen, setNewJobOpen] = useState(false);
  const [acting, setActing] = useState(false);
  const [armedDeleteId, setArmedDeleteId] = useState<number | null>(null);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);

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

  // Stamp the board's "Updated hh:mm:ss" after each successful task fetch.
  useEffect(() => {
    if (tasks.data) setUpdatedAt(new Date());
  }, [tasks.data]);

  // WebSocket events → instant refresh of every panel (polling stays as net).
  const refreshAll = useCallback(() => {
    void tasks.refresh();
    void stats.refresh();
    void workers.refresh();
    void detail.refresh();
  }, [tasks, stats, workers, detail]);

  const refreshRef = useRef(refreshAll);
  useEffect(() => {
    refreshRef.current = refreshAll;
  }, [refreshAll]);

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

  const s = stats.data;
  const statCards = s
    ? [
        { icon: <LayoutGrid className="h-4 w-4" />, label: "Total jobs", value: Object.values(s.tasksByStatus).reduce((a, b) => a + b, 0), iconBg: "bg-sky-50 text-sky-600", border: "border-l-sky-500" },
        { icon: <Zap className="h-4 w-4" />, label: "Running now", value: s.runningNow, iconBg: "bg-blue-50 text-blue-600", border: "border-l-blue-500" },
        { icon: <CheckCircle2 className="h-4 w-4" />, label: "Scheduled", value: s.tasksByStatus["SCHEDULED"] ?? 0, iconBg: "bg-emerald-50 text-emerald-600", border: "border-l-emerald-500" },
        { icon: <Hourglass className="h-4 w-4" />, label: "Waiting / blocked", value: (s.tasksByStatus["PAUSED"] ?? 0) + (s.tasksByStatus["STOPPED"] ?? 0), iconBg: "bg-amber-50 text-amber-600", border: "border-l-amber-500" },
        { icon: <AlertTriangle className="h-4 w-4" />, label: "Failed / timeout", value: (s.tasksByStatus["ERROR"] ?? 0) + (s.tasksByStatus["TIMEOUT"] ?? 0) + (s.tasksByStatus["DEAD"] ?? 0), iconBg: "bg-red-50 text-red-600", border: "border-l-red-500" },
        { icon: <Server className="h-4 w-4" />, label: "Live workers", value: s.workersOnline, iconBg: "bg-violet-50 text-violet-600", border: "border-l-violet-500", chip: s.workersOnline > 0 ? "ONLINE" : undefined },
      ]
    : [];

  const runAction = useCallback(
    async (action: TaskAction, task: TaskDto | null) => {
      if (!task) return;
      setActing(true);
      try {
        if (action === "delete") {
          await api(`/api/tasks/${task.id}`, { method: "DELETE" });
          toast.success(`Đã xóa task ${task.taskName}`);
          if (selectedId === task.id) setSelectedId(null);
        } else if (action === "run") {
          await api(`/api/tasks/${task.id}/trigger`, { method: "POST" });
          toast.success("Đã kích hoạt chạy ngay");
        } else if (action === "pause") {
          await api(`/api/tasks/${task.id}/pause`, { method: "POST" });
          toast.success("Đã tạm dừng task");
        } else {
          await api(`/api/tasks/${task.id}/resume`, { method: "POST" });
          toast.success("Đã tiếp tục task");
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

  const pill = SOCKET_PILL[socketStatus];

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
          <Button
            variant="outline"
            className="h-9 gap-2 rounded-xl"
            onClick={() => refreshRef.current()}
          >
            <RotateCw className="h-3.5 w-3.5" /> Refresh
          </Button>
          <Button
            className="h-9 gap-2 rounded-xl bg-blue-600 hover:bg-blue-700"
            disabled={!isAdmin}
            title={isAdmin ? "Tạo job mới" : "Cần quyền ADMIN để thao tác"}
            onClick={() => setNewJobOpen(true)}
          >
            <Plus className="h-4 w-4" /> New job
          </Button>
        </div>
      </div>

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

      {/* Board + right column */}
      <div className="mt-5 grid gap-4 xl:grid-cols-[minmax(0,1fr)_360px]">
        <JobBoard
          tasks={tasks.data?.items ?? []}
          loading={tasks.loading}
          updatedAt={updatedAt}
          q={queryInput}
          onQueryChange={setQueryInput}
          status={status}
          onStatusChange={setStatus}
          isAdmin={isAdmin}
          selectedId={selectedId}
          onSelect={(task) => setSelectedId(task.id)}
          onAction={(action, task) => {
            if (action === "delete") setArmedDeleteId(task.id);
            void runAction(action, task);
          }}
        />

        <div className="space-y-4 xl:sticky xl:top-20 xl:max-h-[calc(100vh-6rem)] xl:self-start xl:overflow-y-auto xl:pr-1">
          <WorkerMonitor workers={workers.data ?? []} loading={workers.loading} />
          <JobInspector
            detail={detail.data}
            loading={detail.loading}
            isAdmin={isAdmin}
            acting={acting}
            armedDelete={armedDeleteId !== null && armedDeleteId === selectedId}
            onClose={() => setSelectedId(null)}
            onAction={(action) => {
              const task = detail.data?.task ?? null;
              if (action === "delete") setArmedDeleteId(task?.id ?? null);
              void runAction(action, task);
            }}
          />
        </div>
      </div>

      <NewTaskDialog
        open={newJobOpen}
        onOpenChange={setNewJobOpen}
        onCreated={() => refreshRef.current()}
      />
    </div>
  );
}

