"use client";

import { useMemo, useState } from "react";
import { ChevronDown, ChevronRight, FolderTree, Network, RefreshCw, Search, X } from "lucide-react";
import { cn } from "@/lib/utils";
import { buildBoard, totalTasks, type FolderCounts, type FolderNode } from "@/lib/board-tree";
import { statusToken } from "@/lib/status-token";
import type { TaskDto } from "@/lib/batch-types";
import { Input } from "@/components/ui/input";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { TaskCard, type TaskAction } from "./task-card";

const STATUS_OPTIONS = [
  { value: "ALL", label: "Tất cả trạng thái" },
  { value: "SCHEDULED", label: statusToken("SCHEDULED").label },
  { value: "RUNNING", label: statusToken("RUNNING").label },
  { value: "PAUSED", label: statusToken("PAUSED").label },
  { value: "ERROR", label: statusToken("ERROR").label },
  { value: "TIMEOUT", label: statusToken("TIMEOUT").label },
  { value: "DEAD", label: statusToken("DEAD").label },
  { value: "STOPPED", label: statusToken("STOPPED").label },
  { value: "COMPLETED", label: statusToken("COMPLETED").label },
];

type JobBoardProps = {
  tasks: TaskDto[];
  loading: boolean;
  /** Fetch error — shown with a retry button instead of a silent empty board. */
  error: Error | null;
  onRetry: () => void;
  updatedAt: Date | null;
  q: string;
  onQueryChange: (q: string) => void;
  status: string;
  onStatusChange: (status: string) => void;
  isAdmin: boolean;
  selectedId: number | null;
  onSelect: (task: TaskDto) => void;
  onAction: (action: TaskAction, task: TaskDto) => void;
  /** Task id đang được pin trong watchlist (widget dashboard). */
  isTaskWatched: (id: number) => boolean;
  /** Bật/tắt pin cho task — mutate watchlist rồi refresh. */
  onToggleWatch: (task: TaskDto) => void;
};

const KIND_LABEL: Record<FolderNode["kind"], string> = {
  site: "Nhánh site",
  system: "Nhánh hệ thống",
  function: "Nhánh module/chức năng",
};

export function JobBoard(props: JobBoardProps) {
  const { tasks, loading, error, onRetry, updatedAt, q, onQueryChange, status, onStatusChange } = props;
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());

  const tree = useMemo(() => buildBoard(tasks), [tasks]);
  const count = totalTasks(tree);

  function toggle(key: string) {
    setCollapsed((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  }

  const hasFilter = q.trim().length > 0 || status !== "ALL";

  return (
    <section className="rounded-2xl border border-stone-200/80 bg-white shadow-sm">
      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-stone-100 px-4 py-3">
        <div className="flex items-center gap-2">
          <FolderTree className="h-4 w-4 text-sky-600" />
          <h2 className="text-sm font-semibold text-stone-800">Job board</h2>
          <span className="text-xs text-muted-foreground">
            Cập nhật lúc{" "}
            {updatedAt ? updatedAt.toLocaleTimeString("vi-VN", { hour12: false }) : "—"}
          </span>
        </div>
        <div className="flex items-center gap-2">
          <div className="relative">
            <SearchIcon />
            <Input
              value={q}
              onChange={(e) => onQueryChange(e.target.value)}
              placeholder="Tìm task / function code..."
              className="h-8 w-52 rounded-lg pl-8 text-xs md:w-64"
            />
          </div>
          <Select value={status} onValueChange={onStatusChange}>
            <SelectTrigger className="h-8 w-44 rounded-lg text-xs">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              {STATUS_OPTIONS.map((opt) => (
                <SelectItem key={opt.value} value={opt.value} className="text-xs">
                  {opt.label}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
          <button
            type="button"
            title="Xóa bộ lọc"
            onClick={() => {
              onQueryChange("");
              onStatusChange("ALL");
            }}
            disabled={!hasFilter}
            className="rounded-lg border border-stone-200 p-1.5 text-stone-500 transition hover:bg-stone-50 hover:text-stone-700 disabled:opacity-30"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>

      <div className="p-3">
        {error && !tasks.length ? (
          <div className="flex flex-col items-center gap-2 py-14 text-center">
            <Network className="h-8 w-8 text-red-300" />
            <p className="text-sm font-medium text-red-700">Không tải được danh sách task</p>
            <p className="max-w-md text-xs text-muted-foreground">{error.message}</p>
            <button
              type="button"
              onClick={onRetry}
              className="mt-1 inline-flex items-center gap-1.5 rounded-lg border border-stone-200 px-3 py-1.5 text-xs font-medium text-stone-700 transition hover:bg-stone-50"
            >
              <RefreshCw className="h-3.5 w-3.5" /> Thử tải lại
            </button>
          </div>
        ) : loading && !tasks.length ? (
          <div className="space-y-3">
            {Array.from({ length: 4 }).map((_, i) => (
              <Skeleton key={i} className="h-24 rounded-xl" />
            ))}
          </div>
        ) : count === 0 ? (
          <div className="flex flex-col items-center gap-2 py-14 text-center">
            <Network className="h-8 w-8 text-stone-300" />
            <p className="text-sm font-medium text-stone-700">
              {hasFilter ? "Không có task nào khớp bộ lọc" : "Chưa có task nào"}
            </p>
            <p className="text-xs text-muted-foreground">
              {hasFilter
                ? "Thử xóa bộ lọc hoặc đổi từ khóa tìm kiếm."
                : "Tạo job mới để bắt đầu — task sẽ xuất hiện trên board sau khi tạo."}
            </p>
          </div>
        ) : (
          <div className="space-y-1.5">
            {tree.map((node) => (
              <FolderRow
                key={node.key}
                node={node}
                depth={0}
                collapsed={collapsed}
                onToggle={toggle}
                {...props}
              />
            ))}
          </div>
        )}
      </div>
    </section>
  );
}

function SearchIcon() {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-stone-400"
    >
      <circle cx="11" cy="11" r="7" />
      <path d="m20 20-3.5-3.5" />
    </svg>
  );
}

function FolderRow({
  node,
  depth,
  collapsed,
  onToggle,
  ...rest
}: {
  node: FolderNode;
  depth: number;
  collapsed: Set<string>;
  onToggle: (key: string) => void;
} & Omit<JobBoardProps, "tasks" | "loading" | "error" | "onRetry" | "updatedAt" | "q" | "onQueryChange" | "status" | "onStatusChange">) {
  const isCollapsed = collapsed.has(node.key);
  const childCount = node.tasks.length + totalTasks(node.folders);

  return (
    <div
      className={cn(depth > 0 && "ml-4 border-l border-stone-200/80 pl-3")}
      style={{ marginLeft: depth > 0 ? undefined : undefined }}
    >
      <button
        type="button"
        onClick={() => onToggle(node.key)}
        className={cn(
          "flex w-full items-center gap-2 rounded-lg border border-stone-200/70 bg-stone-50/60 px-3 py-2 text-left transition hover:bg-stone-100/70",
          depth === 0 && "bg-stone-100/80",
        )}
      >
        {isCollapsed ? (
          <ChevronRight className="h-3.5 w-3.5 shrink-0 text-stone-400" />
        ) : (
          <ChevronDown className="h-3.5 w-3.5 shrink-0 text-stone-400" />
        )}
        <Network className="h-3.5 w-3.5 shrink-0 text-sky-600" />
        <span className="text-xs font-semibold text-stone-700">{node.label}</span>
        <span className="text-[11px] text-muted-foreground">
          {KIND_LABEL[node.kind]} · {childCount} task{childCount !== 1 ? "s" : ""}
        </span>
        <span className="ml-auto flex items-center gap-2 text-[11px] text-stone-500">
          <FolderDots counts={node.counts} />
        </span>
      </button>

      {!isCollapsed && (
        <div className="mt-1.5 space-y-1.5">
          {node.folders.map((child) => (
            <FolderRow
              key={child.key}
              node={child}
              depth={depth + 1}
              collapsed={collapsed}
              onToggle={onToggle}
              {...rest}
            />
          ))}
          {node.tasks.length > 0 && (
            <div className={cn("grid gap-2", node.tasks.length > 1 && "sm:grid-cols-2 xl:grid-cols-3")}>
              {node.tasks.map((task) => (
                <TaskCard
                  key={task.id}
                  task={task}
                  isAdmin={rest.isAdmin}
                  selected={rest.selectedId === task.id}
                  watched={rest.isTaskWatched(task.id)}
                  onToggleWatch={rest.onToggleWatch}
                  onSelect={rest.onSelect}
                  onAction={rest.onAction}
                />
              ))}
            </div>
          )}
        </div>
      )}
    </div>
  );
}

function FolderDots({ counts }: { counts: FolderCounts }) {
  const groups: { key: keyof FolderCounts; color: string; label: string }[] = [
    { key: "done", color: "bg-emerald-500", label: "Hoàn thành" },
    { key: "scheduled", color: "bg-teal-500", label: "Đã lên lịch" },
    { key: "active", color: "bg-cyan-500", label: "Đang chạy / tạm dừng" },
    { key: "failed", color: "bg-red-500", label: "Lỗi / quá hạn" },
  ];
  return (
    <>
      {groups.map((g) => (
        <span key={g.key} className="inline-flex items-center gap-1" title={g.label}>
          <span className={cn("inline-block h-1.5 w-1.5 rounded-full", g.color)} />
          <span className="tabular-nums">{counts[g.key]}</span>
        </span>
      ))}
    </>
  );
}
