"use client";

import { useEffect, useRef, useState } from "react";
import { CalendarClock, Clock, MoreHorizontal, Pause, Pencil, Pin, PinOff, Play, RotateCcw, Trash2, Zap } from "lucide-react";
import { cn } from "@/lib/utils";
import { fmtDateTime, fmtRelative } from "@/lib/batch-format";
import { MANUAL_RUN_TOKEN, cnChip, statusToken } from "@/lib/status-token";
import type { TaskDto } from "@/lib/batch-types";
import { useI18n } from "@/lib/i18n";
import { HealthBadge } from "./health-panel";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";

export type TaskAction = "run" | "pause" | "resume" | "reactivate" | "delete" | "edit";

/** Statuses whose tasks can carry a manual run request (mirrors backend policy). */
export const RUNNABLE_STATUSES = ["SCHEDULED", "PAUSED", "ERROR", "TIMEOUT", "DEAD"];

/** Unified status chip: Vietnamese label, raw technical value in the tooltip. */
export function StatusChip({ status, className }: { status: string; className?: string }) {
  const token = statusToken(status);
  return (
    <span
      title={`${status} — ${token.label}`}
      className={cn(cnChip(status), className)}
    >
      {token.pulse && (
        <span className="inline-block h-1.5 w-1.5 rounded-full bg-current animate-pulse" />
      )}
      {token.label}
    </span>
  );
}

/** Small status dot color used in folder summaries. */
export function statusDotColor(status: string): string {
  return statusToken(status).dot;
}

type TaskCardProps = {
  task: TaskDto;
  isAdmin: boolean;
  selected: boolean;
  /** Đang nằm trong watchlist của user (widget dashboard). */
  watched?: boolean;
  /** Bật/tắt pin — undefined khi watchlist chưa load xong. */
  onToggleWatch?: (task: TaskDto) => void;
  onSelect: (task: TaskDto) => void;
  onAction: (action: TaskAction, task: TaskDto) => void;
};

export function TaskCard({ task, isAdmin, selected, watched, onToggleWatch, onSelect, onAction }: TaskCardProps) {
  const { t } = useI18n();
  const [armed, setArmed] = useState(false);
  const armTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => () => {
    if (armTimer.current) clearTimeout(armTimer.current);
  }, []);

  function armDelete() {
    setArmed(true);
    if (armTimer.current) clearTimeout(armTimer.current);
    armTimer.current = setTimeout(() => setArmed(false), 4000);
  }

  const guard = (title: string) => (isAdmin ? title : "Cần quyền ADMIN để thao tác");

  let lifecycle: { label: string; at: string | null; tone: string };
  if (task.status === "ERROR" || task.status === "TIMEOUT" || task.status === "DEAD") {
    lifecycle = { label: "Chạy lỗi lúc", at: task.lastRunAt, tone: "text-red-600" };
  } else if (task.status === "COMPLETED") {
    lifecycle = { label: "Hoàn thành lúc", at: task.lastRunAt, tone: "text-emerald-600" };
  } else if (task.status === "RUNNING") {
    lifecycle = { label: "Bắt đầu lúc", at: task.claimedAt ?? task.lastRunAt, tone: "text-cyan-700" };
  } else if (task.status === "PAUSED") {
    lifecycle = { label: "Tạm dừng — lịch không chạy tới khi Tiếp tục", at: task.lastRunAt, tone: "text-stone-500" };
  } else {
    lifecycle = { label: "Chạy tới lúc", at: task.nextRunAt, tone: "text-teal-700" };
  }

  const actionable = RUNNABLE_STATUSES.includes(task.status);
  const manualPending = task.lastTriggerType === "MANUAL" && Boolean(task.lastTriggerId);

  return (
    <div
      data-task-id={task.id}
      onClick={() => onSelect(task)}
      className={cn(
        "group cursor-pointer rounded-xl border bg-white p-3.5 transition hover:border-sky-300 hover:shadow-sm",
        selected ? "border-sky-400 ring-1 ring-sky-200" : "border-stone-200",
      )}
    >
      <div className="flex items-center justify-between gap-2">
        <span className="rounded-md bg-stone-100 px-1.5 py-0.5 font-mono text-[11px] text-stone-500">
          #{task.id}
        </span>
        <span className="flex items-center gap-1.5">
          {manualPending && (
            <span
              title={`Yêu cầu chạy tay lúc ${fmtDateTime(task.lastTriggerAt)} — chờ scheduler/worker`}
              className={cn(cnChip("REQUESTED"), "px-1.5 py-0")}
            >
              {MANUAL_RUN_TOKEN.dot && <span className={cn("inline-block h-1.5 w-1.5 rounded-full", MANUAL_RUN_TOKEN.dot, task.status === "RUNNING" && "animate-pulse")} />}
              Chạy tay
            </span>
          )}
          <StatusChip status={task.status} />
        </span>
      </div>

      <button
        type="button"
        className="mt-2 block w-full text-left text-sm font-semibold leading-snug text-stone-800 hover:text-sky-700"
        onClick={(e) => {
          e.stopPropagation();
          onSelect(task);
        }}
      >
        {task.taskName}
      </button>

      {task.description && (
        <p className="mt-1 line-clamp-2 text-xs leading-relaxed text-muted-foreground">
          {task.description}
        </p>
      )}

      <div className="mt-2 border-t border-dashed border-stone-100 pt-2">
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-1.5 text-xs text-stone-500">
            {task.scheduleType === "ONCE" ? (
              <CalendarClock className="h-3.5 w-3.5 shrink-0" />
            ) : (
              <Clock className="h-3.5 w-3.5 shrink-0" />
            )}
            <span className="font-mono">{task.cronExpression ?? (task.scheduledTime ? fmtDateTime(task.scheduledTime) : "—")}</span>
          </div>
          {task.healthScore !== null && (
            <HealthBadge score={task.healthScore} level={task.healthLevel} compact />
          )}
        </div>
        <p className="mt-1 text-[11px] text-muted-foreground">
          Lần chạy gần nhất: {task.lastRunAt ? fmtRelative(task.lastRunAt) : "chưa từng chạy"}
        </p>
      </div>

      <div className="mt-2.5 flex items-center justify-between border-t border-dashed border-stone-100 pt-2">
        <p className={cn("text-xs font-medium", lifecycle.tone)}>
          {lifecycle.label} {lifecycle.at && lifecycle.label !== "Tạm dừng — lịch không chạy tới khi Tiếp tục" ? fmtRelative(lifecycle.at) : ""}
        </p>
        <DropdownMenu>
          <DropdownMenuTrigger asChild onClick={(e) => e.stopPropagation()}>
            <button
              type="button"
              aria-label="Thao tác khác"
              className="rounded-md p-1 text-stone-400 hover:bg-stone-100 hover:text-stone-600"
            >
              <MoreHorizontal className="h-4 w-4" />
            </button>
          </DropdownMenuTrigger>
          <DropdownMenuContent align="end" className="w-56">
            <DropdownMenuItem
              disabled={!isAdmin || !actionable || Boolean(task.lastTriggerId)}
              onClick={() => onAction("run", task)}
            >
              <Zap className="mr-2 h-3.5 w-3.5" /> Chạy ngay…
            </DropdownMenuItem>
            <DropdownMenuItem disabled={!isAdmin} onClick={() => onAction("edit", task)}>
              <Pencil className="mr-2 h-3.5 w-3.5" /> Sửa lịch / cấu hình…
            </DropdownMenuItem>
            {task.status === "PAUSED" ? (
              <DropdownMenuItem disabled={!isAdmin} onClick={() => onAction("resume", task)}>
                <Play className="mr-2 h-3.5 w-3.5" /> Tiếp tục lịch chạy
              </DropdownMenuItem>
            ) : (
              <DropdownMenuItem
                disabled={!isAdmin || task.status !== "SCHEDULED"}
                onClick={() => onAction("pause", task)}
              >
                <Pause className="mr-2 h-3.5 w-3.5" /> Tạm dừng lịch chạy
              </DropdownMenuItem>
            )}
            {(task.status === "ERROR" || task.status === "TIMEOUT" || task.status === "DEAD") && (
              <DropdownMenuItem
                disabled={!isAdmin}
                onClick={() => onAction("reactivate", task)}
              >
                <RotateCcw className="mr-2 h-3.5 w-3.5" /> Kích hoạt lại lịch (về SCHEDULED)
              </DropdownMenuItem>
            )}
            <DropdownMenuItem
              disabled={!isAdmin}
              className="text-red-600 focus:text-red-700"
              onClick={() => onAction("delete", task)}
            >
              <Trash2 className="mr-2 h-3.5 w-3.5" /> Xóa task
            </DropdownMenuItem>
          </DropdownMenuContent>
        </DropdownMenu>
      </div>

      <div className="mt-2 flex items-center gap-1.5" onClick={(e) => e.stopPropagation()}>
        {onToggleWatch !== undefined && (
          <IconAction
            title={watched ? t("pin.unwatchTask") : t("pin.watchTask")}
            onClick={() => onToggleWatch(task)}
            active={watched}
          >
            {watched ? <PinOff className="h-3.5 w-3.5" /> : <Pin className="h-3.5 w-3.5" />}
          </IconAction>
        )}
        {armed ? (
          <button
            type="button"
            title="Xóa vĩnh viễn?"
            disabled={!isAdmin}
            onClick={() => {
              setArmed(false);
              onAction("delete", task);
            }}
            className="rounded-lg border border-red-300 bg-red-50 px-2.5 py-1 text-[11px] font-semibold text-red-700 hover:bg-red-100 disabled:cursor-not-allowed disabled:opacity-50"
          >
            Xóa vĩnh viễn?
          </button>
        ) : null}
        {actionable && (
          <IconAction
            title={
              task.lastTriggerId
                ? `Đã có yêu cầu chạy đang chờ (runId ${task.lastTriggerId}) — không ghi đè`
                : guard("Chạy ngay — override tham số lần chạy")
            }
            disabled={!isAdmin || Boolean(task.lastTriggerId)}
            onClick={() => onAction("run", task)}
          >
            <Zap className="h-3.5 w-3.5" />
          </IconAction>
        )}
        {task.status === "RUNNING" && (
          <span
            title="Task đang chạy — không thể chạy trùng; đợi lần chạy kết thúc"
            className="inline-flex cursor-not-allowed items-center rounded-lg border border-cyan-200 bg-cyan-50 p-1.5 text-cyan-600 opacity-70"
          >
            <Zap className="h-3.5 w-3.5" />
          </span>
        )}
        <IconAction
          title={guard("Sửa lịch / cấu hình")}
          disabled={!isAdmin}
          onClick={() => onAction("edit", task)}
        >
          <Pencil className="h-3.5 w-3.5" />
        </IconAction>
        {task.status === "PAUSED" ? (
          <IconAction
            title={guard("Tiếp tục lịch chạy")}
            disabled={!isAdmin}
            onClick={() => onAction("resume", task)}
          >
            <Play className="h-3.5 w-3.5" />
          </IconAction>
        ) : (
          task.status === "SCHEDULED" && (
            <IconAction
              title={guard("Tạm dừng lịch chạy")}
              disabled={!isAdmin}
              onClick={() => onAction("pause", task)}
            >
              <Pause className="h-3.5 w-3.5" />
            </IconAction>
          )
        )}
        {!armed && (
          <IconAction
            title={guard("Xóa task")}
            disabled={!isAdmin}
            onClick={armDelete}
          >
            <Trash2 className="h-3.5 w-3.5" />
          </IconAction>
        )}
      </div>
    </div>
  );
}

function IconAction({
  title,
  disabled,
  onClick,
  active,
  children,
}: {
  title: string;
  /** Optional — the pin toggle never disables. */
  disabled?: boolean;
  onClick: () => void;
  /** Pin state — active buttons get the sky accent. */
  active?: boolean;
  children: React.ReactNode;
}) {
  return (
    <button
      type="button"
      title={title}
      disabled={disabled}
      onClick={onClick}
      className={cn(
        "rounded-lg border bg-white p-1.5 transition disabled:cursor-not-allowed disabled:opacity-40",
        active
          ? "border-sky-300 bg-sky-50 text-sky-700 hover:bg-sky-100"
          : "border-stone-200 text-stone-500 hover:border-stone-300 hover:bg-stone-50 hover:text-stone-700",
      )}
    >
      {children}
    </button>
  );
}
