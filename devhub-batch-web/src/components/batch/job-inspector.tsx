"use client";

import { CalendarClock, Clock, Loader2, Pause, Play, Trash2, X, Zap } from "lucide-react";
import { cn } from "@/lib/utils";
import { fmtDateTime, fmtDuration, fmtRelative } from "@/lib/batch-format";
import type { TaskDetail } from "@/lib/batch-types";
import { StatusChip, type TaskAction } from "./task-card";

type JobInspectorProps = {
  detail: TaskDetail | null;
  loading: boolean;
  isAdmin: boolean;
  acting: boolean;
  armedDelete: boolean;
  onClose: () => void;
  onAction: (action: TaskAction) => void;
};

const LOG_DOT: Record<string, string> = {
  SUCCESS: "bg-emerald-500",
  COMPLETED: "bg-emerald-500",
  FAILED: "bg-red-500",
  TIMEOUT: "bg-orange-500",
};

const LOG_LABEL: Record<string, string> = {
  SUCCESS: "Thành công",
  FAILED: "Thất bại",
  TIMEOUT: "Quá hạn",
  COMPLETED: "Hoàn thành",
};

export function JobInspector(props: JobInspectorProps) {
  const { detail, loading, isAdmin, acting, armedDelete, onClose, onAction } = props;

  return (
    <section className="rounded-2xl border border-stone-200/80 bg-white shadow-sm">
      <div className="flex items-center justify-between border-b border-stone-100 px-4 py-3">
        <h2 className="text-xs font-semibold uppercase tracking-wider text-stone-500">
          Job inspector
        </h2>
        <button
          type="button"
          title="Đóng inspector"
          onClick={onClose}
          className="rounded-md p-1 text-stone-400 transition hover:bg-stone-100 hover:text-stone-600"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      </div>

      {!detail ? (
        <div className="px-4 py-10 text-center">
          <p className="text-xs text-muted-foreground">
            {loading ? "Đang tải chi tiết task..." : "Chọn một task trên job board để xem chi tiết, log thực thi và thao tác nhanh."}
          </p>
        </div>
      ) : (
        <InspectorBody
          detail={detail}
          isAdmin={isAdmin}
          acting={acting}
          armedDelete={armedDelete}
          onAction={onAction}
        />
      )}
    </section>
  );
}

function InspectorBody({
  detail,
  isAdmin,
  acting,
  armedDelete,
  onAction,
}: {
  detail: TaskDetail;
  isAdmin: boolean;
  acting: boolean;
  armedDelete: boolean;
  onAction: (action: TaskAction) => void;
}) {
  const task = detail.task;
  const logs = detail.recentLogs ?? [];
  const lastFailed = logs.find((l) => l.status === "FAILED" || l.status === "TIMEOUT");
  const guard = (title: string) => (isAdmin ? title : "Cần quyền ADMIN để thao tác");
  const actionable = ["SCHEDULED", "PAUSED", "ERROR", "TIMEOUT"].includes(task.status);

  return (
    <div className="px-4 pb-4 pt-3">
      <div className="flex items-center justify-between gap-2">
        <span className="rounded-md bg-stone-100 px-1.5 py-0.5 font-mono text-[11px] text-stone-500">
          #{task.id}
        </span>
        <StatusChip status={task.status} />
      </div>

      <p className="mt-2 break-all text-sm font-semibold leading-snug text-stone-800">
        {task.taskName}
      </p>
      {task.description && (
        <p className="mt-1 text-xs leading-relaxed text-muted-foreground">{task.description}</p>
      )}

      <div className="mt-3 space-y-1.5 text-xs text-stone-600">
        <div className="flex items-center gap-1.5">
          {task.scheduleType === "ONCE" ? (
            <CalendarClock className="h-3.5 w-3.5 shrink-0 text-stone-400" />
          ) : (
            <Clock className="h-3.5 w-3.5 shrink-0 text-stone-400" />
          )}
          <span className="font-mono">
            {task.cronExpression ?? (task.scheduledTime ? fmtDateTime(task.scheduledTime) : "—")}
          </span>
        </div>
        <p className="text-[11px] text-muted-foreground">
          {task.scheduleType} · {task.timezone} · misfire {task.misfirePolicy}
          {task.functionCode ? ` · ${task.functionCode}` : ""}
        </p>
      </div>

      <dl className="mt-3 grid grid-cols-2 gap-1.5 text-[11px]">
        <Info label="Last run" value={task.lastRunAt ? fmtRelative(task.lastRunAt) : "—"} />
        <Info label="Next run" value={task.nextRunAt ? fmtDateTime(task.nextRunAt) : "—"} />
        <Info label="Worker" value={task.workerId ?? "—"} mono />
        <Info label="Priority" value={String(task.priority ?? 0)} />
        <Info label="Timeout" value={`${task.timeoutSeconds ?? 0}s`} />
        <Info label="Requeue" value={task.requeueOnFailure ? "Bật" : "Tắt"} />
      </dl>

      {(task.status === "ERROR" || task.status === "TIMEOUT" || task.status === "DEAD") && (
        <p className="mt-3 rounded-lg border border-red-200 bg-red-50 px-2.5 py-2 text-[11px] leading-snug text-red-700">
          {lastFailed?.errorMessage ?? lastFailed?.result ?? "Task đang ở trạng thái lỗi — xem log thực thi bên dưới."}
        </p>
      )}

      <div className="mt-3">
        <p className="text-[11px] font-semibold uppercase tracking-wide text-stone-400">
          Recent executions
        </p>
        <div className="mt-1.5 space-y-1">
          {logs.length === 0 ? (
            <p className="py-2 text-[11px] text-muted-foreground">
              Chưa có lần chạy nào được ghi nhận cho task này.
            </p>
          ) : (
            logs.slice(0, 6).map((log) => (
              <div
                key={log.id}
                className="flex items-center justify-between gap-2 rounded-lg border border-stone-100 bg-stone-50/60 px-2.5 py-1.5"
              >
                <span className="flex items-center gap-1.5 text-[11px] font-medium text-stone-700">
                  <span
                    className={cn(
                      "inline-block h-1.5 w-1.5 rounded-full",
                      LOG_DOT[log.status] ?? "bg-stone-400",
                    )}
                  />
                  {LOG_LABEL[log.status] ?? log.status}
                </span>
                <span className="flex items-center gap-2 text-[10px] text-muted-foreground">
                  <span>{fmtDuration(log.durationMs)}</span>
                  <span>{fmtRelative(log.executedAt)}</span>
                </span>
              </div>
            ))
          )}
        </div>
      </div>

      <div className="mt-3.5 flex flex-wrap items-center gap-1.5" onClick={(e) => e.preventDefault()}>
        {armedDelete ? (
          <button
            type="button"
            title="Xóa vĩnh viễn?"
            disabled={!isAdmin || acting}
            onClick={() => onAction("delete")}
            className="rounded-lg border border-red-300 bg-red-50 px-3 py-1.5 text-xs font-semibold text-red-700 hover:bg-red-100 disabled:cursor-not-allowed disabled:opacity-50"
          >
            Xóa vĩnh viễn?
          </button>
        ) : (
          <button
            type="button"
            title={guard("Xóa task")}
            disabled={!isAdmin || acting}
            onClick={() => onAction("delete")}
            className="inline-flex items-center gap-1.5 rounded-lg border border-stone-200 bg-white px-3 py-1.5 text-xs text-stone-600 transition hover:border-red-200 hover:bg-red-50 hover:text-red-700 disabled:cursor-not-allowed disabled:opacity-40"
          >
            <Trash2 className="h-3.5 w-3.5" /> Xóa task
          </button>
        )}
        {actionable && (
          <button
            type="button"
            title={guard("Chạy ngay")}
            disabled={!isAdmin || acting}
            onClick={() => onAction("run")}
            className="inline-flex items-center gap-1.5 rounded-lg border border-sky-200 bg-sky-50 px-3 py-1.5 text-xs font-medium text-sky-700 transition hover:bg-sky-100 disabled:cursor-not-allowed disabled:opacity-40"
          >
            {acting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Zap className="h-3.5 w-3.5" />}
            Chạy ngay
          </button>
        )}
        {task.status === "PAUSED" ? (
          <button
            type="button"
            title={guard("Tiếp tục lịch chạy")}
            disabled={!isAdmin || acting}
            onClick={() => onAction("resume")}
            className="inline-flex items-center gap-1.5 rounded-lg border border-emerald-200 bg-emerald-50 px-3 py-1.5 text-xs font-medium text-emerald-700 transition hover:bg-emerald-100 disabled:cursor-not-allowed disabled:opacity-40"
          >
            <Play className="h-3.5 w-3.5" /> Tiếp tục
          </button>
        ) : (
          actionable && (
            <button
              type="button"
              title={guard("Tạm dừng lịch chạy")}
              disabled={!isAdmin || acting}
              onClick={() => onAction("pause")}
              className="inline-flex items-center gap-1.5 rounded-lg border border-stone-200 bg-white px-3 py-1.5 text-xs text-stone-600 transition hover:bg-stone-50 disabled:cursor-not-allowed disabled:opacity-40"
            >
              <Pause className="h-3.5 w-3.5" /> Tạm dừng
            </button>
          )
        )}
      </div>
    </div>
  );
}

function Info({ label, value, mono }: { label: string; value: string; mono?: boolean }) {
  return (
    <div className="rounded-lg border border-stone-100 bg-stone-50/60 px-2 py-1.5">
      <dt className="text-[10px] uppercase tracking-wide text-stone-400">{label}</dt>
      <dd className={cn("mt-0.5 truncate text-stone-700", mono && "font-mono text-[11px]")}>
        {value}
      </dd>
    </div>
  );
}
