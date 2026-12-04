"use client";

import { useState } from "react";
import { toast } from "sonner";
import { AlertTriangle, Clock, Pin, PinOff, Radar, RefreshCw } from "lucide-react";
import { cn } from "@/lib/utils";
import { fmtDuration, fmtRelative } from "@/lib/batch-format";
import { statusToken } from "@/lib/status-token";
import type { TaskWatch, WorkerWatch } from "@/lib/batch-types";
import { Skeleton } from "@/components/ui/skeleton";
import type { WatchlistApi } from "@/hooks/use-watchlist";

/**
 * Widget "Theo dõi của tôi" trên dashboard: các task/worker đã pin kèm sức
 * khỏe gộp (trạng thái, lần chạy tới, tỷ lệ thành công 10 lần gần nhất,
 * heartbeat) + phần pin thiếu entity báo rõ thay vì âm thầm mất row.
 * Mutation + alert logic nằm ở useWatchlist; component này chỉ hiển thị
 * (mọi label qua i18n — vi/en theo LanguageToggle).
 */

type T = WatchlistApi["t"];

type WatchlistWidgetProps = {
  watchlist: WatchlistApi;
  /** Select a pinned task on the board (desktop) or open inspector (mobile). */
  onSelectTask: (taskId: number) => void;
  className?: string;
};

export function WatchlistWidget({ watchlist, onSelectTask, className }: WatchlistWidgetProps) {
  const { detail, loading, error, refresh, removeWatch, t } = watchlist;
  const [busy, setBusy] = useState<string | null>(null);

  async function unwatch(entityType: "TASK" | "WORKER", entityId: string) {
    setBusy(`${entityType}:${entityId}`);
    try {
      await removeWatch(entityType, entityId);
    } catch {
      // Round 3 (review): lỗi unwatch phải được báo cho người dùng thay vì
      // thành unhandled rejection — `void unwatch(...)` không ai catch.
      // ops-console có toast riêng cho path của nó; widget tự báo ở đây.
      toast.error(t("toast.watchRemoveFailed"));
    } finally {
      setBusy(null);
    }
  }

  const hasItems =
    (detail?.tasks.length ?? 0) > 0 ||
    (detail?.workers.length ?? 0) > 0 ||
    (detail?.missingTasks.length ?? 0) > 0 ||
    (detail?.missingWorkers.length ?? 0) > 0;

  return (
    <section className={cn("rounded-2xl border border-stone-200/80 bg-white shadow-sm", className)}>
      <div className="flex items-center justify-between border-b border-stone-100 px-4 py-3">
        <div className="flex items-center gap-2">
          <Pin className="h-3.5 w-3.5 text-sky-600" />
          <h2 className="text-sm font-semibold text-stone-800">{t("watchlist.title")}</h2>
        </div>
        <button
          type="button"
          title={t("watchlist.title")}
          onClick={() => void refresh()}
          className="rounded-md p-1 text-stone-400 transition hover:bg-stone-100 hover:text-stone-600"
        >
          <RefreshCw className="h-3.5 w-3.5" />
        </button>
      </div>

      {error ? (
        <p className="px-4 py-6 text-center text-xs text-red-600">{t("watchlist.error")}</p>
      ) : loading && !detail ? (
        <div className="space-y-2 px-4 py-4">
          <Skeleton className="h-16 rounded-xl" />
          <Skeleton className="h-16 rounded-xl" />
        </div>
      ) : !hasItems ? (
        <div className="px-4 py-6 text-center">
          <Radar className="mx-auto h-6 w-6 text-stone-300" />
          <p className="mt-2 text-sm font-medium text-stone-700">{t("watchlist.empty.title")}</p>
          <p className="mx-auto mt-1 max-w-[30ch] text-[11px] leading-relaxed text-muted-foreground">
            {t("watchlist.empty.hint")}
          </p>
        </div>
      ) : (
        <div className="space-y-2 px-4 py-3">
          {detail?.tasks.map((task) => (
            <TaskRow
              key={task.id}
              task={task}
              t={t}
              busy={busy === `TASK:${task.id}`}
              onSelect={() => onSelectTask(task.id)}
              onUnwatch={() => void unwatch("TASK", String(task.id))}
            />
          ))}
          {detail?.workers.map((worker) => (
            <WorkerRow
              key={worker.workerId}
              worker={worker}
              t={t}
              busy={busy === `WORKER:${worker.workerId}`}
              onUnwatch={() => void unwatch("WORKER", worker.workerId)}
            />
          ))}
          {detail?.missingTasks.map((id) => (
            <MissingRow
              key={`missing-task-${id}`}
              text={t("watchlist.missing.task", { id })}
              busy={busy === `TASK:${id}`}
              onUnwatch={() => void unwatch("TASK", String(id))}
              unwatchLabel={t("watchlist.missing.remove")}
            />
          ))}
          {detail?.missingWorkers.map((id) => (
            <MissingRow
              key={`missing-worker-${id}`}
              text={t("watchlist.missing.worker", { id })}
              busy={busy === `WORKER:${id}`}
              onUnwatch={() => void unwatch("WORKER", id)}
              unwatchLabel={t("watchlist.missing.remove")}
            />
          ))}
        </div>
      )}
    </section>
  );
}

function TaskRow({ task, t, busy, onSelect, onUnwatch }: {
  task: TaskWatch;
  t: T;
  busy: boolean;
  onSelect: () => void;
  onUnwatch: () => void;
}) {
  const down = task.status === "ERROR" || task.status === "TIMEOUT" || task.status === "DEAD";
  const scheduleLabel =
    task.status === "PAUSED" ? t("watchlist.task.nextRunPaused")
    : task.status === "COMPLETED" ? t("watchlist.task.completedAt")
    : t("watchlist.task.nextRun");
  return (
    <div className="rounded-xl border border-stone-200/80 bg-white px-3 py-2.5">
      <div className="flex items-center justify-between gap-2">
        <button
          type="button"
          onClick={onSelect}
          className="min-w-0 truncate text-left text-sm font-semibold text-stone-800 hover:text-sky-700"
          title={task.taskName}
        >
          {task.taskName}
        </button>
        <span className="flex shrink-0 items-center gap-1.5">
          <StatusPill status={task.status} />
          <UnwatchButton busy={busy} onClick={onUnwatch} title={t("pin.unwatchTask")} />
        </span>
      </div>
      <div className="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-stone-500">
        <span className="inline-flex items-center gap-1">
          <Clock className="h-3 w-3 shrink-0" />
          {(task.nextRunAt
            ? `${scheduleLabel} ${fmtRelative(task.nextRunAt)}`
            : `${t("watchlist.task.lastRun")} ${task.lastRunAt ? fmtRelative(task.lastRunAt) : "—"}`)}
        </span>
        {task.runsWindow > 0 ? (
          <>
            <span title={t("watchlist.task.successRate")}>
              <b
                className={cn(
                  "tabular-nums",
                  task.successRatePct < 50 ? "text-red-600" : task.successRatePct < 80 ? "text-amber-600" : "text-emerald-600",
                )}
              >
                {Math.round(task.successRatePct)}%
              </b>{" "}
              {t("watchlist.task.successSuffix")}
            </span>
            {task.avgDurationMs !== null && (
              <span title={t("watchlist.task.avgDuration")} className="tabular-nums">
                {t("watchlist.task.avgDuration")} {fmtDuration(task.avgDurationMs)}
              </span>
            )}
          </>
        ) : (
          <span>{t("watchlist.task.noRuns")}</span>
        )}
      </div>
      {down && (
        <p className="mt-1.5 flex items-start gap-1 rounded-lg border border-red-200 bg-red-50 px-2 py-1 text-[11px] leading-snug text-red-700">
          <AlertTriangle className="mt-0.5 h-3 w-3 shrink-0" />
          {t("watchlist.task.downNote")}
        </p>
      )}
    </div>
  );
}

function WorkerRow({ worker, t, busy, onUnwatch }: {
  worker: WorkerWatch;
  t: T;
  busy: boolean;
  onUnwatch: () => void;
}) {
  const dot = worker.status === "ONLINE" ? "bg-emerald-500" : worker.status === "STALE" ? "bg-amber-500" : "bg-stone-400";
  const down = worker.status === "STALE" || worker.status === "OFFLINE";
  return (
    <div className="rounded-xl border border-stone-200/80 bg-white px-3 py-2.5">
      <div className="flex items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-2">
          <span className={cn("inline-block h-2 w-2 shrink-0 rounded-full", dot)} />
          <p className="min-w-0 truncate text-sm font-semibold text-stone-800" title={worker.workerId}>
            {worker.workerId}
          </p>
        </div>
        <span className="flex shrink-0 items-center gap-1.5">
          <span className="text-[11px] text-stone-500">{worker.status}</span>
          <UnwatchButton busy={busy} onClick={onUnwatch} title={t("pin.unwatchWorker")} />
        </span>
      </div>
      <p className="mt-1 text-[11px] text-stone-500">
        {t("watchlist.worker.heartbeat")}: {worker.lastHeartbeatAt ? fmtRelative(worker.lastHeartbeatAt) : "—"}
        {worker.currentTaskName
          ? ` · ${t("watchlist.worker.running", { task: worker.currentTaskName })}`
          : ` · ${t("watchlist.worker.idle")}`}
      </p>
      {down && (
        <p className="mt-1.5 flex items-start gap-1 rounded-lg border border-amber-200 bg-amber-50 px-2 py-1 text-[11px] leading-snug text-amber-800">
          <AlertTriangle className="mt-0.5 h-3 w-3 shrink-0" />
          {t("watchlist.worker.downNote")}
        </p>
      )}
    </div>
  );
}

function MissingRow({ text, busy, onUnwatch, unwatchLabel }: {
  text: string;
  busy: boolean;
  onUnwatch: () => void;
  unwatchLabel: string;
}) {
  return (
    <div className="flex items-center justify-between gap-2 rounded-xl border border-dashed border-stone-300 bg-stone-50 px-3 py-2">
      <p className="min-w-0 truncate text-xs text-stone-500" title={text}>
        <AlertTriangle className="mr-1 inline h-3 w-3 shrink-0 text-amber-500" />
        {text}
      </p>
      <UnwatchButton busy={busy} onClick={onUnwatch} title={unwatchLabel} />
    </div>
  );
}

function StatusPill({ status }: { status: string }) {
  const token = statusToken(status);
  return (
    <span title={token.technical || status} className={cn("rounded-md border px-1.5 py-0.5 text-[10px] font-medium", token.chip)}>
      {token.label}
    </span>
  );
}

function UnwatchButton({ busy, onClick, title }: { busy: boolean; onClick: () => void; title?: string }) {
  return (
    <button
      type="button"
      title={title}
      aria-label={title}
      disabled={busy}
      onClick={onClick}
      className="rounded-md p-1 text-stone-300 transition hover:bg-stone-100 hover:text-stone-600 disabled:opacity-40"
    >
      <PinOff className="h-3.5 w-3.5" />
    </button>
  );
}
