"use client";

import { useEffect, useRef, useState } from "react";
import { CalendarClock, Clock, MoreHorizontal, Pause, Play, Trash2, Zap } from "lucide-react";
import { cn } from "@/lib/utils";
import { fmtDateTime, fmtRelative } from "@/lib/batch-format";
import { boardStatusLabel } from "@/lib/board-tree";
import type { TaskDto } from "@/lib/batch-types";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";

const CHIP_CLASSES: Record<string, string> = {
  SCHEDULED: "border-teal-200 bg-teal-50 text-teal-700",
  RUNNING: "border-amber-300 bg-amber-50 text-amber-800",
  PAUSED: "border-stone-300 bg-stone-100 text-stone-600",
  STOPPED: "border-stone-300 bg-stone-100 text-stone-500",
  ERROR: "border-red-200 bg-red-50 text-red-700",
  TIMEOUT: "border-orange-200 bg-orange-50 text-orange-700",
  DEAD: "border-red-300 bg-red-100 text-red-800",
  COMPLETED: "border-emerald-200 bg-emerald-50 text-emerald-700",
  SUCCESS: "border-emerald-200 bg-emerald-50 text-emerald-700",
  FAILED: "border-red-200 bg-red-50 text-red-700",
};

export type TaskAction = "run" | "pause" | "resume" | "delete";

export function StatusChip({ status }: { status: string }) {
  return (
    <span
      className={cn(
        "inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-medium",
        CHIP_CLASSES[status] ?? "border-stone-300 bg-stone-100 text-stone-600",
      )}
    >
      {status === "RUNNING" && (
        <span className="inline-block h-1.5 w-1.5 rounded-full bg-current animate-pulse" />
      )}
      {boardStatusLabel(status)}
    </span>
  );
}

/** Small status dot color used in folder summaries. */
export function statusDotColor(status: string): string {
  if (status === "COMPLETED" || status === "SUCCESS") return "bg-emerald-500";
  if (status === "SCHEDULED") return "bg-teal-500";
  if (status === "RUNNING" || status === "PAUSED") return "bg-amber-500";
  return "bg-red-500";
}

type TaskCardProps = {
  task: TaskDto;
  isAdmin: boolean;
  selected: boolean;
  onSelect: (task: TaskDto) => void;
  onAction: (action: TaskAction, task: TaskDto) => void;
};

export function TaskCard({ task, isAdmin, selected, onSelect, onAction }: TaskCardProps) {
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
    lifecycle = { label: "Last failed", at: task.lastRunAt, tone: "text-red-600" };
  } else if (task.status === "COMPLETED") {
    lifecycle = { label: "Last run", at: task.lastRunAt, tone: "text-emerald-600" };
  } else if (task.status === "RUNNING") {
    lifecycle = { label: "Started", at: task.lastRunAt, tone: "text-amber-600" };
  } else {
    lifecycle = { label: "Next run", at: task.nextRunAt, tone: "text-sky-600" };
  }

  const actionable = ["SCHEDULED", "PAUSED", "ERROR", "TIMEOUT"].includes(task.status);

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
        <StatusChip status={task.status} />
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

      <div className="mt-2.5 border-t border-dashed border-stone-100 pt-2">
        <div className="flex items-center gap-1.5 text-xs text-stone-500">
          {task.scheduleType === "ONCE" ? (
            <CalendarClock className="h-3.5 w-3.5 shrink-0" />
          ) : (
            <Clock className="h-3.5 w-3.5 shrink-0" />
          )}
          <span className="font-mono">{task.cronExpression ?? (task.scheduledTime ? fmtDateTime(task.scheduledTime) : "—")}</span>
        </div>
      </div>

      <div className="mt-2.5 flex items-center justify-between border-t border-dashed border-stone-100 pt-2">
        <p className={cn("text-xs font-medium", lifecycle.tone)}>
          {lifecycle.label} {lifecycle.at ? fmtRelative(lifecycle.at) : "—"}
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
          <DropdownMenuContent align="end" className="w-52">
            <DropdownMenuItem
              disabled={!isAdmin || !actionable}
              onClick={() => onAction("run", task)}
            >
              <Zap className="mr-2 h-3.5 w-3.5" /> Chạy ngay
            </DropdownMenuItem>
            {task.status === "PAUSED" ? (
              <DropdownMenuItem disabled={!isAdmin} onClick={() => onAction("resume", task)}>
                <Play className="mr-2 h-3.5 w-3.5" /> Tiếp tục lịch chạy
              </DropdownMenuItem>
            ) : (
              <DropdownMenuItem disabled={!isAdmin} onClick={() => onAction("pause", task)}>
                <Pause className="mr-2 h-3.5 w-3.5" /> Tạm dừng lịch chạy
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
            title={guard("Chạy ngay")}
            disabled={!isAdmin}
            onClick={() => onAction("run", task)}
          >
            <Zap className="h-3.5 w-3.5" />
          </IconAction>
        )}
        {task.status === "PAUSED" ? (
          <IconAction
            title={guard("Tiếp tục lịch chạy")}
            disabled={!isAdmin}
            onClick={() => onAction("resume", task)}
          >
            <Play className="h-3.5 w-3.5" />
          </IconAction>
        ) : (
          actionable && (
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
  children,
}: {
  title: string;
  disabled: boolean;
  onClick: () => void;
  children: React.ReactNode;
}) {
  return (
    <button
      type="button"
      title={title}
      disabled={disabled}
      onClick={onClick}
      className="rounded-lg border border-stone-200 bg-white p-1.5 text-stone-500 transition hover:border-stone-300 hover:bg-stone-50 hover:text-stone-700 disabled:cursor-not-allowed disabled:opacity-40"
    >
      {children}
    </button>
  );
}
