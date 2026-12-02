import { cn } from "@/lib/utils";

/**
 * Single source of truth for status presentation across the board cards,
 * inspector, execution timeline and toasts.
 *
 * Rules (see the ops plan):
 *  - color is never the only signal: every chip carries a Vietnamese label
 *    (the raw technical status stays available via tooltip / detail);
 *  - RUNNING uses a gentle pulse, not a hard blink;
 *  - Paused is neutral gray, waiting/blocked is amber, timeout is deep orange,
 *    DEAD is deep red, worker stale is gray/light-red.
 */

export type StatusTone =
  | "scheduled" // teal — waiting for its regular schedule
  | "requested" // blue — run request accepted, waiting for scheduler/worker
  | "running"   // cyan/blue — a worker is executing (gentle pulse)
  | "success"   // green — run finished fine
  | "paused"    // neutral gray — schedule suspended
  | "waiting"   // amber — needs attention / blocked
  | "failed"    // red — run failed, detail available
  | "timeout"   // deep orange — timed out
  | "dead"      // deep red — retry budget exhausted
  | "stopped"   // gray — stopped for good
  | "workerOnline"
  | "workerStale"
  | "workerOffline"
  | "neutral";

export interface StatusToken {
  tone: StatusTone;
  /** Vietnamese display label (UI language policy). */
  label: string;
  /** Raw technical value for the tooltip. */
  technical: string;
  /** chip border/bg/text classes. */
  chip: string;
  /** solid dot color. */
  dot: string;
  /** text-only color (timeline rows, inline text). */
  text: string;
  /** soft background tint. */
  bg: string;
  pulse?: boolean;
}

const T = (token: StatusToken): StatusToken => token;

export const STATUS_TOKENS: Record<string, StatusToken> = {
  // --- task lifecycle --------------------------------------------------------
  SCHEDULED: T({
    tone: "scheduled",
    label: "Đã lên lịch",
    technical: "SCHEDULED",
    chip: "border-teal-200 bg-teal-50 text-teal-700",
    dot: "bg-teal-500",
    text: "text-teal-700",
    bg: "bg-teal-50",
  }),
  RUNNING: T({
    tone: "running",
    label: "Đang chạy",
    technical: "RUNNING",
    chip: "border-cyan-200 bg-cyan-50 text-cyan-700",
    dot: "bg-cyan-500",
    text: "text-cyan-700",
    bg: "bg-cyan-50",
    pulse: true,
  }),
  PAUSED: T({
    tone: "paused",
    label: "Đã tạm dừng",
    technical: "PAUSED",
    chip: "border-stone-300 bg-stone-100 text-stone-600",
    dot: "bg-stone-400",
    text: "text-stone-600",
    bg: "bg-stone-100",
  }),
  STOPPED: T({
    tone: "stopped",
    label: "Dừng hẳn",
    technical: "STOPPED",
    chip: "border-stone-300 bg-stone-100 text-stone-500",
    dot: "bg-stone-400",
    text: "text-stone-500",
    bg: "bg-stone-100",
  }),
  ERROR: T({
    tone: "failed",
    label: "Lỗi",
    technical: "ERROR",
    chip: "border-red-200 bg-red-50 text-red-700",
    dot: "bg-red-500",
    text: "text-red-700",
    bg: "bg-red-50",
  }),
  TIMEOUT: T({
    tone: "timeout",
    label: "Quá hạn",
    technical: "TIMEOUT",
    chip: "border-orange-200 bg-orange-50 text-orange-700",
    dot: "bg-orange-500",
    text: "text-orange-700",
    bg: "bg-orange-50",
  }),
  DEAD: T({
    tone: "dead",
    label: "Hết lượt thử lại",
    technical: "DEAD",
    chip: "border-rose-300 bg-rose-100 text-rose-800",
    dot: "bg-rose-600",
    text: "text-rose-700",
    bg: "bg-rose-50",
  }),
  COMPLETED: T({
    tone: "success",
    label: "Hoàn thành",
    technical: "COMPLETED",
    chip: "border-emerald-200 bg-emerald-50 text-emerald-700",
    dot: "bg-emerald-500",
    text: "text-emerald-700",
    bg: "bg-emerald-50",
  }),

  // --- execution log statuses -------------------------------------------------
  SUCCESS: T({
    tone: "success",
    label: "Thành công",
    technical: "SUCCESS",
    chip: "border-emerald-200 bg-emerald-50 text-emerald-700",
    dot: "bg-emerald-500",
    text: "text-emerald-700",
    bg: "bg-emerald-50",
  }),
  FAILED: T({
    tone: "failed",
    label: "Thất bại",
    technical: "FAILED",
    chip: "border-red-200 bg-red-50 text-red-700",
    dot: "bg-red-500",
    text: "text-red-700",
    bg: "bg-red-50",
  }),

  // --- run-request phases ------------------------------------------------------
  REQUESTED: T({
    tone: "requested",
    label: "Đã nhận yêu cầu — đang chờ scheduler",
    technical: "REQUESTED",
    chip: "border-blue-200 bg-blue-50 text-blue-700",
    dot: "bg-blue-500",
    text: "text-blue-700",
    bg: "bg-blue-50",
    pulse: true,
  }),
  QUEUED: T({
    tone: "requested",
    label: "Đang chờ worker",
    technical: "QUEUED",
    chip: "border-blue-200 bg-blue-50 text-blue-700",
    dot: "bg-blue-500",
    text: "text-blue-700",
    bg: "bg-blue-50",
    pulse: true,
  }),

  // --- worker registry ----------------------------------------------------------
  ONLINE: T({
    tone: "workerOnline",
    label: "Online",
    technical: "ONLINE",
    chip: "border-emerald-200 bg-emerald-50 text-emerald-700",
    dot: "bg-emerald-500",
    text: "text-emerald-700",
    bg: "bg-emerald-50",
    pulse: true,
  }),
  STALE: T({
    tone: "workerStale",
    label: "Mất heartbeat",
    technical: "STALE",
    chip: "border-amber-200 bg-amber-50 text-amber-700",
    dot: "bg-amber-400",
    text: "text-amber-700",
    bg: "bg-amber-50",
  }),
  OFFLINE: T({
    tone: "workerOffline",
    label: "Offline",
    technical: "OFFLINE",
    chip: "border-red-200 bg-red-50/70 text-red-400",
    dot: "bg-stone-400",
    text: "text-stone-500",
    bg: "bg-stone-100",
  }),
};

const FALLBACK: StatusToken = T({
  tone: "neutral",
  label: "—",
  technical: "",
  chip: "border-stone-300 bg-stone-100 text-stone-600",
  dot: "bg-stone-400",
  text: "text-stone-600",
  bg: "bg-stone-100",
});

export function statusToken(status: string | null | undefined): StatusToken {
  if (!status) return FALLBACK;
  return STATUS_TOKENS[status.toUpperCase()] ?? { ...FALLBACK, label: status, technical: status };
}

/** Chip class list helper. */
export function chipClass(status: string | null | undefined): string {
  return statusToken(status).chip;
}

export function cnChip(status: string | null | undefined, extra?: string): string {
  return cn("inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-medium", chipClass(status), extra);
}

/** Manual-run chip (Chạy ngay request) — always blue "requested" tone. */
export const MANUAL_RUN_TOKEN = T({
  tone: "requested",
  label: "Chạy tay",
  technical: "MANUAL",
  chip: "border-blue-200 bg-blue-50 text-blue-700",
  dot: "bg-blue-500",
  text: "text-blue-700",
  bg: "bg-blue-50",
});
