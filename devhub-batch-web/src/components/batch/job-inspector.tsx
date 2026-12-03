"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  CalendarClock,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Clock,
  Copy,
  FileText,
  History,
  Loader2,
  Pause,
  Pencil,
  Pin,
  PinOff,
  Play,
  RotateCcw,
  Terminal,
  Trash2,
  X,
  Zap,
} from "lucide-react";
import { cn } from "@/lib/utils";
import { api } from "@/lib/batch-api";
import { useI18n } from "@/lib/i18n";
import {
  fmtDateTime,
  fmtDuration,
  fmtRelative,
  fmtTime,
  prettyJson,
  shortRunId,
} from "@/lib/batch-format";
import { statusToken } from "@/lib/status-token";
import type { LogDto, LogPage, TaskDetail } from "@/lib/batch-types";
import type { RunTrackingState } from "@/hooks/use-run-tracking";
import { useTaskHealth } from "@/hooks/use-task-health";
import { HealthPanel, RunStrip } from "./health-panel";
import { StatusChip, type TaskAction } from "./task-card";

type JobInspectorProps = {
  detail: TaskDetail | null;
  loading: boolean;
  isAdmin: boolean;
  acting: boolean;
  armedDelete: boolean;
  /** Bumped on every data refresh (WS event or polling tick). */
  refreshTick: number;
  /** Run request being followed (phase already derived by the console). */
  tracked: RunTrackingState | null;
  /** Log row the console wants to open (e.g. from "Xem log lần chạy này"). */
  highlightLogId: number | null;
  onClose: () => void;
  onAction: (action: TaskAction) => void;
  onEdit: () => void;
  onDismissTracking: () => void;
  /** Task đang được pin trong watchlist — undefined ẩn nút. */
  watched?: boolean;
  /** Bật/tắt pin task đang mở. */
  onToggleWatch?: () => void;
};

const LOG_FILTERS = [
  { value: "ALL", label: "Tất cả" },
  { value: "SUCCESS", label: "Thành công" },
  { value: "FAILED", label: "Thất bại" },
  { value: "TIMEOUT", label: "Quá hạn" },
] as const;

const TIME_WINDOWS = [
  { value: "all", label: "Mọi thời điểm" },
  { value: "24h", label: "24 giờ qua" },
  { value: "7d", label: "7 ngày qua" },
  { value: "30d", label: "30 ngày qua" },
] as const;

const PAGE_SIZE = 10;

export function JobInspector(props: JobInspectorProps) {
  const { detail, loading, onClose, watched, onToggleWatch } = props;
  const { t } = useI18n();
  return (
    <section className="rounded-2xl border border-stone-200/80 bg-white shadow-sm">
      <div className="flex items-center justify-between border-b border-stone-100 px-4 py-3">
        <h2 className="text-xs font-semibold uppercase tracking-wider text-stone-500">
          Job inspector
        </h2>
        <div className="flex items-center gap-1.5">
          {detail && onToggleWatch !== undefined && (
            <button
              type="button"
              title={watched ? t("pin.unwatchTask") : t("pin.watchTask")}
              aria-label={watched ? t("pin.unwatchTask") : t("pin.watchTask")}
              onClick={onToggleWatch}
              className={cn(
                "rounded-lg border p-1.5 transition",
                watched
                  ? "border-sky-300 bg-sky-50 text-sky-700 hover:bg-sky-100"
                  : "border-stone-200 bg-white text-stone-400 hover:bg-stone-50 hover:text-stone-600",
              )}
            >
              {watched ? <PinOff className="h-3.5 w-3.5" /> : <Pin className="h-3.5 w-3.5" />}
            </button>
          )}
          <button
            type="button"
            title="Đóng inspector"
            onClick={onClose}
            className="rounded-md p-1 text-stone-400 transition hover:bg-stone-100 hover:text-stone-600"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>

      {!detail ? (
        <div className="px-4 py-10 text-center">
          <p className="text-xs text-muted-foreground">
            {loading
              ? "Đang tải chi tiết task..."
              : "Chọn một task trên job board để xem chi tiết, lịch sử chạy và thao tác nhanh."}
          </p>
        </div>
      ) : (
        /* key theo task id: useBatchPolling không reset detail.data khi đổi
         * task — không remount sẽ flash dữ liệu của task cũ trên task mới. */
        <InspectorBody key={detail.task.id} {...props} detail={detail} />
      )}
    </section>
  );
}

function InspectorBody({
  detail,
  isAdmin,
  acting,
  armedDelete,
  refreshTick,
  tracked,
  highlightLogId,
  onAction,
  onEdit,
  onDismissTracking,
}: JobInspectorProps & { detail: TaskDetail }) {
  const { t } = useI18n();
  const task = detail.task;

  /* --- health breakdown ("Chẩn đoán trước khi hỏng") ---
   * Fetch khi đổi task và khi console refresh (WS event / poll tick). */
  const health = useTaskHealth(task.id, refreshTick);

  /* --- execution history state (paged, filtered) --- */
  const [logFilter, setLogFilter] = useState<(typeof LOG_FILTERS)[number]["value"]>("ALL");
  const [timeWindow, setTimeWindow] = useState<(typeof TIME_WINDOWS)[number]["value"]>("all");
  const [history, setHistory] = useState<LogDto[]>([]);
  const [historyTotal, setHistoryTotal] = useState(0);
  const [historyPage, setHistoryPage] = useState(1);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [expandedLogId, setExpandedLogId] = useState<number | null>(null);
  const highlightRef = useRef<HTMLDivElement | null>(null);

  const windowFrom = useCallback((window: string): string | null => {
    if (window === "all") return null;
    const ms = window === "24h" ? 24 * 3600_000 : window === "7d" ? 7 * 24 * 3600_000 : 30 * 24 * 3600_000;
    const iso = new Date(Date.now() - ms).toISOString();
    // API DATETIME is UTC wall clock "yyyy-MM-ddTHH:mm:ss".
    return iso.slice(0, 19);
  }, []);

  const loadHistory = useCallback(
    async (page: number, append: boolean) => {
      setHistoryLoading(true);
      try {
        const params = new URLSearchParams({ page: String(page), size: String(PAGE_SIZE) });
        if (logFilter !== "ALL") params.set("status", logFilter);
        const from = windowFrom(timeWindow);
        if (from) params.set("from", from);
        const data = await api<LogPage>(`/api/tasks/${task.id}/logs?${params.toString()}`);
        setHistory((prev) => (append ? [...prev, ...data.items] : data.items));
        setHistoryTotal(data.total);
        setHistoryPage(page);
      } catch {
        // Keep the previous list; the next refresh tick retries.
      } finally {
        setHistoryLoading(false);
      }
    },
    [task.id, logFilter, timeWindow, windowFrom],
  );

  // Initial load + reload on filter change. The fetch defers to a macrotask
  // so setState never runs synchronously inside the effect body (cascading
  // renders — see react.dev/learn/you-might-not-need-an-effect).
  useEffect(() => {
    const timer = setTimeout(() => void loadHistory(1, false), 0);
    return () => clearTimeout(timer);
  }, [loadHistory]);

  // Silent refresh when console data ticks (WS event / poll), preserving page.
  useEffect(() => {
    if (refreshTick <= 0) return;
    const timer = setTimeout(() => void loadHistory(historyPage, historyPage > 1), 0);
    return () => clearTimeout(timer);
  }, [refreshTick]);

  // Auto-open the log the console highlighted ("Xem log lần chạy này") —
  // reset the filters first so the requested row is actually in the list.
  // Adjust-state-during-render (documented React pattern) instead of an effect.
  const [prevHighlight, setPrevHighlight] = useState<number | null>(null);
  if (highlightLogId !== prevHighlight) {
    setPrevHighlight(highlightLogId);
    if (highlightLogId !== null) {
      setLogFilter("ALL");
      setTimeWindow("all");
      setExpandedLogId(highlightLogId);
    }
  }
  useEffect(() => {
    if (highlightLogId === null || expandedLogId !== highlightLogId) return;
    const timer = setTimeout(() => {
      highlightRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
    }, 150);
    return () => clearTimeout(timer);
  }, [highlightLogId, expandedLogId]);

  const latestLog = detail.recentLogs?.[0] ?? null;
  const guard = (title: string) => (isAdmin ? title : "Cần quyền ADMIN để thao tác");
  const actionable = ["SCHEDULED", "PAUSED", "ERROR", "TIMEOUT", "DEAD"].includes(task.status);
  const failedState = task.status === "ERROR" || task.status === "TIMEOUT" || task.status === "DEAD";

  return (
    <div className="px-4 pb-4 pt-3">
      {/* --- 1. Tổng quan ------------------------------------------------- */}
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
      {!isAdmin && (
        <p className="mt-2 rounded-lg border border-stone-200 bg-stone-50 px-2.5 py-1.5 text-[11px] text-stone-500">
          Bạn đang ở quyền VIEWER — chỉ xem, không thao tác được.
        </p>
      )}

      {/* Run-request tracker (REQUESTED → RUNNING → terminal) */}
      {tracked && tracked.taskId === task.id && (
        <RunTracker
          tracked={tracked}
          claimedAt={task.claimedAt}
          onDismiss={onDismissTracking}
          onViewLog={(logId) => {
            setLogFilter("ALL");
            setTimeWindow("all");
            setExpandedLogId(logId);
          }}
        />
      )}

      {/* --- 1b. Sức khỏe task (Chẩn đoán trước khi hỏng) ----------------- */}
      <div className="mt-3">
        <HealthPanel health={health.data} loading={health.loading} error={health.error} />
        <RunStrip
          statuses={(detail.recentLogs ?? []).map((log) => log.status)}
          title={t("health.recentRunsTitle")}
        />
      </div>

      {/* --- 2. Lịch & cấu hình ------------------------------------------- */}
      <SectionTitle icon={<CalendarClock className="h-3.5 w-3.5" />}>Lịch &amp; cấu hình</SectionTitle>
      <div className="mt-1.5 space-y-1.5 text-xs text-stone-600">
        <div className="flex items-center gap-1.5">
          {task.scheduleType === "ONCE" ? (
            <Clock className="h-3.5 w-3.5 shrink-0 text-stone-400" />
          ) : (
            <CalendarClock className="h-3.5 w-3.5 shrink-0 text-stone-400" />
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
        <Info label="Lần chạy tới" value={task.nextRunAt ? fmtDateTime(task.nextRunAt) : "—"} />
        <Info label="Lần chạy gần nhất" value={task.lastRunAt ? fmtRelative(task.lastRunAt) : "—"} />
        <Info label="Worker" value={task.workerId ?? "—"} mono />
        <Info label="Priority" value={String(task.priority ?? 0)} />
        <Info label="Timeout" value={`${task.timeoutSeconds ?? 0}s`} />
        <Info
          label="Thử lại"
          value={`${task.attemptCount ?? 0}/${task.maxAttempt ?? "—"} (requeue ${task.requeueOnFailure ? "bật" : "tắt"})`}
        />
      </dl>

      {(task.status === "ERROR" || task.status === "TIMEOUT" || task.status === "DEAD") && latestLog && (
        <div className="mt-3 rounded-lg border border-red-200 bg-red-50 px-2.5 py-2 text-[11px] leading-snug text-red-700">
          <p className="font-semibold">{statusToken(latestLog.status).label} — lỗi gần nhất:</p>
          <p className="mt-1 break-words">
            {latestLog.errorMessage ?? latestLog.result ?? "Task đang ở trạng thái lỗi — xem lịch sử thực thi bên dưới."}
          </p>
          <button
            type="button"
            className="mt-1.5 font-medium text-red-700 underline underline-offset-2 hover:text-red-800"
            onClick={() => {
              setLogFilter("ALL");
              setTimeWindow("all");
              setExpandedLogId(latestLog.id);
            }}
          >
            Mở chi tiết lần chạy này →
          </button>
        </div>
      )}

      {task.parameters && (
        <details className="mt-3 rounded-lg border border-stone-200 bg-stone-50/60 px-2.5 py-2">
          <summary className="cursor-pointer select-none text-[11px] font-semibold text-stone-600">
            Tham số mặc định (đã che secret)
          </summary>
          <pre className="mt-1.5 max-h-32 overflow-auto whitespace-pre-wrap break-all font-mono text-[10px] leading-relaxed text-stone-600">
            {prettyJson(task.parameters)}
          </pre>
        </details>
      )}

      {/* --- Run ngay label ------------------------------------------------ */}
      {task.lastTriggerType === "MANUAL" && task.lastTriggerId && (
        <p className="mt-3 inline-flex items-center gap-1.5 rounded-lg border border-blue-200 bg-blue-50 px-2.5 py-1.5 text-[11px] text-blue-700">
          <Zap className="h-3 w-3" />
          Chạy tay lần gần nhất: {task.lastTriggeredBy ?? "—"} yêu cầu {fmtRelative(task.lastTriggerAt)} (run {shortRunId(task.lastTriggerId)})
        </p>
      )}

      {/* --- 3. Lần chạy gần nhất ------------------------------------------ */}
      <SectionTitle icon={<InfoIcon className="h-3.5 w-3.5" />}>Lần chạy gần nhất</SectionTitle>
      {latestLog ? (
        <LatestRunRow
          log={latestLog}
          onOpen={() => {
            setLogFilter("ALL");
            setTimeWindow("all");
            setExpandedLogId(latestLog.id);
          }}
        />
      ) : (
        <p className="rounded-lg border border-dashed border-stone-200 bg-stone-50/60 px-2.5 py-2 text-[11px] leading-relaxed text-muted-foreground">
          Task chưa từng chạy — chưa có log thực thi nào. Đây là trạng thái bình thường cho task mới tạo;
          lịch sử sẽ xuất hiện sau lần chạy đầu tiên (không phải lỗi dữ liệu).
        </p>
      )}

      {/* --- 4. Lịch sử thực thi ------------------------------------------- */}
      <SectionTitle icon={<History className="h-3.5 w-3.5" />}>
        Lịch sử thực thi {historyTotal > 0 && <span className="ml-1 font-normal text-stone-400">({historyTotal})</span>}
      </SectionTitle>
      <div className="mt-1.5 flex flex-wrap items-center gap-1">
        {LOG_FILTERS.map((f) => (
          <button
            key={f.value}
            type="button"
            onClick={() => setLogFilter(f.value)}
            className={cn(
              "rounded-lg border px-2 py-1 text-[10px] font-medium transition",
              logFilter === f.value
                ? "border-sky-300 bg-sky-50 text-sky-700"
                : "border-stone-200 bg-white text-stone-500 hover:bg-stone-50",
            )}
          >
            {f.label}
          </button>
        ))}
        <select
          value={timeWindow}
          onChange={(e) => setTimeWindow(e.target.value as typeof timeWindow)}
          className="ml-auto rounded-lg border border-stone-200 bg-white px-1.5 py-1 text-[10px] text-stone-600"
          title="Khoảng thời gian"
        >
          {TIME_WINDOWS.map((w) => (
            <option key={w.value} value={w.value}>
              {w.label}
            </option>
          ))}
        </select>
      </div>

      <div className="mt-2 space-y-1">
        {history.length === 0 && !historyLoading ? (
          <p className="rounded-lg border border-dashed border-stone-200 bg-stone-50/60 px-2.5 py-3 text-[11px] leading-relaxed text-muted-foreground">
            {historyTotal === 0
              ? "Không có lần chạy nào khớp bộ lọc hiện tại (trạng thái/khoảng thời gian). Thử chuyển về Tất cả / Mọi thời điểm."
              : "Chưa có log thực thi cho task này."}
          </p>
        ) : (
          history.map((log) => (
            <LogRow
              key={log.id}
              log={log}
              expanded={expandedLogId === log.id}
              onToggle={() => setExpandedLogId(expandedLogId === log.id ? null : log.id)}
              highlightRef={highlightLogId === log.id ? highlightRef : undefined}
            />
          ))
        )}
        {historyLoading && (
          <p className="flex items-center gap-1.5 py-1 text-[11px] text-muted-foreground">
            <Loader2 className="h-3 w-3 animate-spin" /> Đang tải lịch sử...
          </p>
        )}
        {history.length < historyTotal && (
          <button
            type="button"
            disabled={historyLoading}
            onClick={() => void loadHistory(historyPage + 1, true)}
            className="flex w-full items-center justify-center gap-1.5 rounded-lg border border-stone-200 py-1.5 text-[11px] font-medium text-stone-600 transition hover:bg-stone-50 disabled:opacity-50"
          >
            <ChevronDown className="h-3 w-3" />
            Xem thêm ({historyTotal - history.length} lần chạy cũ hơn)
          </button>
        )}
      </div>

      {/* --- 5. Thao tác ---------------------------------------------------- */}
      <div className="mt-3.5 flex flex-wrap items-center gap-1.5" onClick={(e) => e.preventDefault()}>
        {actionable && (
          <button
            type="button"
            title={
              task.lastTriggerId
                ? `Đã có yêu cầu chạy đang chờ (runId ${task.lastTriggerId}) — không ghi đè`
                : task.status === "SCHEDULED"
                  ? guard("Chạy ngay — mở hộp thoại override tham số lần chạy")
                  : guard("Chạy thử MỘT LẦN — task quay về trạng thái này khi chạy xong, lịch không tự bật lại")
            }
            disabled={!isAdmin || acting || Boolean(task.lastTriggerId)}
            onClick={() => onAction("run")}
            className={
              task.status === "SCHEDULED"
                ? "inline-flex items-center gap-1.5 rounded-lg border border-blue-300 bg-blue-600 px-3 py-1.5 text-xs font-semibold text-white shadow-sm transition hover:bg-blue-700 disabled:cursor-not-allowed disabled:opacity-40"
                : "inline-flex items-center gap-1.5 rounded-lg border border-amber-300 bg-amber-600 px-3 py-1.5 text-xs font-semibold text-white shadow-sm transition hover:bg-amber-700 disabled:cursor-not-allowed disabled:opacity-40"
            }
          >
            <Zap className="h-3.5 w-3.5" /> {task.status === "SCHEDULED" ? "Chạy ngay" : "Chạy thử một lần"}
          </button>
        )}
        {task.status === "RUNNING" && (
          <span
            title="Task đang chạy — không thể chạy trùng; đợi lần chạy kết thúc"
            className="inline-flex cursor-not-allowed items-center gap-1.5 rounded-lg border border-cyan-200 bg-cyan-50 px-3 py-1.5 text-xs font-medium text-cyan-700 opacity-80"
          >
            <Zap className="h-3.5 w-3.5" /> Đang chạy — khóa chạy trùng
          </span>
        )}
        <button
          type="button"
          title={guard("Sửa lịch/cấu hình/tham số")}
          disabled={!isAdmin || acting}
          onClick={onEdit}
          className="inline-flex items-center gap-1.5 rounded-lg border border-stone-200 bg-white px-3 py-1.5 text-xs text-stone-700 transition hover:border-sky-300 hover:bg-sky-50 hover:text-sky-700 disabled:cursor-not-allowed disabled:opacity-40"
        >
          <Pencil className="h-3.5 w-3.5" /> Sửa
        </button>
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
          task.status === "SCHEDULED" && (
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
        {failedState && (
          <button
            type="button"
            title={guard("Quay về SCHEDULED với lần chạy kế tiếp được tính lại — thao tác tường minh, KHÔNG tự động")}
            disabled={!isAdmin || acting}
            onClick={() => onAction("reactivate")}
            className="inline-flex items-center gap-1.5 rounded-lg border border-teal-200 bg-teal-50 px-3 py-1.5 text-xs font-medium text-teal-700 transition hover:bg-teal-100 disabled:cursor-not-allowed disabled:opacity-40"
          >
            <RotateCcw className="h-3.5 w-3.5" /> Kích hoạt lại lịch
          </button>
        )}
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
            <Trash2 className="h-3.5 w-3.5" /> Xóa
          </button>
        )}
      </div>
    </div>
  );
}

/* ------------------------------------------------------------------ */
/* Run request tracker                                                 */
/* ------------------------------------------------------------------ */

function RunTracker({
  tracked,
  claimedAt,
  onDismiss,
  onViewLog,
}: {
  tracked: RunTrackingState;
  claimedAt: string | null;
  onDismiss: () => void;
  onViewLog: (logId: number) => void;
}) {
  if (tracked.phase === "done") {
    const token = statusToken(tracked.log!.status);
    return (
      <div className={cn("mt-3 rounded-xl border px-3 py-2.5", token.chip)}>
        <div className="flex items-center justify-between gap-2">
          <p className="flex items-center gap-1.5 text-xs font-semibold">
            <CheckCircle2 className="h-3.5 w-3.5" />
            Lần chạy theo yêu cầu của bạn: {token.label}
          </p>
          <button type="button" onClick={onDismiss} className="text-current opacity-60 hover:opacity-100">
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
        <p className="mt-1 text-[11px] opacity-90">
          Thời lượng {fmtDuration(tracked.log!.durationMs)} · worker {tracked.log!.workerId ?? "—"} · run {shortRunId(tracked.runId)}
        </p>
        {tracked.log!.errorMessage && (
          <p className="mt-1 line-clamp-2 break-words text-[11px] opacity-90">{tracked.log!.errorMessage}</p>
        )}
        <button
          type="button"
          onClick={() => onViewLog(tracked.log!.id)}
          className="mt-1.5 inline-flex items-center gap-1 text-[11px] font-semibold underline underline-offset-2"
        >
          <FileText className="h-3 w-3" /> Xem log lần chạy này →
        </button>
      </div>
    );
  }

  if (tracked.phase === "running") {
    return (
      <div className="mt-3 rounded-xl border border-cyan-200 bg-cyan-50 px-3 py-2.5 text-cyan-800">
        <div className="flex items-center justify-between gap-2">
          <p className="flex items-center gap-1.5 text-xs font-semibold">
            <Loader2 className="h-3.5 w-3.5 animate-spin" /> Đang chạy
          </p>
          <button type="button" onClick={onDismiss} className="opacity-60 hover:opacity-100">
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
        <p className="mt-1 text-[11px] opacity-90">
          Worker {tracked.workerId ?? "…"} · bắt đầu {claimedAt ? fmtRelative(claimedAt) : "—"} · run {shortRunId(tracked.runId)}
        </p>
      </div>
    );
  }

  if (tracked.phase === "superseded") {
    return (
      <div className="mt-3 flex items-center justify-between gap-2 rounded-xl border border-stone-200 bg-stone-50 px-3 py-2.5 text-stone-600">
        <p className="text-[11px] leading-relaxed">
          Yêu cầu chạy <span className="font-mono">{shortRunId(tracked.runId)}</span> đã bị thay thế hoặc không còn
          hiệu lực (task đổi trạng thái / có yêu cầu mới hơn).
        </p>
        <button type="button" onClick={onDismiss} className="shrink-0 opacity-60 hover:opacity-100">
          <X className="h-3.5 w-3.5" />
        </button>
      </div>
    );
  }

  return (
    <div className="mt-3 rounded-xl border border-blue-200 bg-blue-50 px-3 py-2.5 text-blue-800">
      <div className="flex items-center justify-between gap-2">
        <p className="flex items-center gap-1.5 text-xs font-semibold">
          <Loader2 className="h-3.5 w-3.5 animate-spin" /> Đã nhận yêu cầu chạy — đang chờ scheduler
        </p>
        <button type="button" onClick={onDismiss} className="opacity-60 hover:opacity-100">
          <X className="h-3.5 w-3.5" />
        </button>
      </div>
      <p className="mt-1 text-[11px] opacity-90">
        Gửi lúc {fmtDateTime(tracked.receivedAt)} · run <span className="font-mono">{shortRunId(tracked.runId)}</span> —
        scheduler sẽ gán worker chạy trong vòng 1 tick poll.
      </p>
    </div>
  );
}

/* ------------------------------------------------------------------ */
/* Latest run row                                                      */
/* ------------------------------------------------------------------ */

function LatestRunRow({ log, onOpen }: { log: LogDto; onOpen: () => void }) {
  const token = statusToken(log.status);
  return (
    <div className="mt-1.5 rounded-xl border border-stone-200/80 bg-white px-2.5 py-2">
      <div className="flex items-center justify-between gap-2">
        <span className={cn("inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium", token.chip)}>
          {token.pulse && <span className="inline-block h-1.5 w-1.5 animate-pulse rounded-full bg-current" />}
          {token.label}
        </span>
        <button
          type="button"
          onClick={onOpen}
          className="inline-flex items-center gap-1 text-[11px] font-medium text-sky-600 hover:text-sky-800"
        >
          <FileText className="h-3 w-3" /> Mở chi tiết
        </button>
      </div>
      <div className="mt-1.5 flex flex-wrap gap-x-3 gap-y-0.5 text-[11px] text-stone-500">
        <span>Chạy lúc {fmtTime(log.startedAt)}</span>
        <span>Thời lượng {fmtDuration(log.durationMs)}</span>
        <span className="font-mono">{log.workerId ?? "—"}</span>
        {log.triggerType === "MANUAL" && (
          <span className="font-medium text-blue-700">Chạy tay (run {shortRunId(log.runId)})</span>
        )}
      </div>
    </div>
  );
}

/* ------------------------------------------------------------------ */
/* History row + expandable detail                                     */
/* ------------------------------------------------------------------ */

function LogRow({
  log,
  expanded,
  onToggle,
  highlightRef,
}: {
  log: LogDto;
  expanded: boolean;
  onToggle: () => void;
  highlightRef?: React.RefObject<HTMLDivElement | null>;
}) {
  const token = statusToken(log.status);
  return (
    <div ref={highlightRef} className="scroll-mt-24">
      <button
        type="button"
        onClick={onToggle}
        title={`${token.label} (${log.status}) — bấm để xem chi tiết`}
        className={cn(
          "flex w-full items-center justify-between gap-2 rounded-lg border px-2.5 py-1.5 text-left transition",
          expanded ? "border-sky-300 bg-sky-50/60" : "border-stone-100 bg-stone-50/60 hover:border-stone-200 hover:bg-stone-100/60",
        )}
      >
        <span className="flex min-w-0 items-center gap-1.5 text-[11px] font-medium text-stone-700">
          {expanded ? (
            <ChevronDown className="h-3 w-3 shrink-0 text-stone-400" />
          ) : (
            <ChevronRight className="h-3 w-3 shrink-0 text-stone-400" />
          )}
          <span className={cn("inline-block h-1.5 w-1.5 shrink-0 rounded-full", token.dot)} />
          <span className="truncate">{token.label}</span>
          {log.triggerType === "MANUAL" && (
            <span className="ml-1 rounded border border-blue-200 bg-blue-50 px-1 text-[9px] font-semibold text-blue-700">
              Tay
            </span>
          )}
        </span>
        <span className="flex shrink-0 items-center gap-2 text-[10px] text-muted-foreground">
          <span className="font-mono">{log.workerId ?? "—"}</span>
          <span>{fmtDuration(log.durationMs)}</span>
          <span>{fmtRelative(log.executedAt)}</span>
        </span>
      </button>

      {expanded && <LogDetail log={log} />}
    </div>
  );
}

function LogDetail({ log }: { log: LogDto }) {
  const [copied, setCopied] = useState<string | null>(null);

  const copy = useCallback(async (label: string, value: string | null) => {
    if (!value) return;
    try {
      await navigator.clipboard.writeText(value);
      setCopied(label);
      setTimeout(() => setCopied(null), 1500);
    } catch {
      /* clipboard unavailable */
    }
  }, []);

  const result = log.result;
  const errorMessage = log.errorMessage;
  const params = prettyJson(log.parametersSnapshot);

  return (
    <div className="mt-1 space-y-2 rounded-lg border border-stone-200 bg-white px-3 py-2.5">
      <dl className="grid grid-cols-2 gap-1.5 text-[11px]">
        <Info label="Bắt đầu" value={fmtDateTime(log.startedAt)} />
        <Info label="Kết thúc" value={fmtDateTime(log.finishedAt)} />
        <Info label="Worker" value={log.workerId ?? "—"} mono />
        <Info label="Thời lượng" value={fmtDuration(log.durationMs)} />
        {log.runId && <Info label="Run ID" value={log.runId} mono />}
        <Info label="Kích hoạt" value={log.triggerType === "MANUAL" ? "Chạy tay" : "Theo lịch"} />
      </dl>

      {errorMessage && (
        <div className="rounded-lg border border-red-200 bg-red-50 px-2.5 py-2">
          <div className="flex items-center justify-between gap-2">
            <p className="flex items-center gap-1 text-[11px] font-semibold text-red-700">
              <Terminal className="h-3 w-3" /> Thông báo lỗi
            </p>
            <CopyButton label="error" copied={copied} onCopy={() => void copy("error", errorMessage)} />
          </div>
          <p className="mt-1 max-h-48 overflow-auto whitespace-pre-wrap break-all font-mono text-[11px] leading-relaxed text-red-700">
            {errorMessage}
          </p>
        </div>
      )}

      <div className="rounded-lg border border-stone-200 bg-stone-50 px-2.5 py-2">
        <div className="flex items-center justify-between gap-2">
          <p className="flex items-center gap-1 text-[11px] font-semibold text-stone-600">
            <FileText className="h-3 w-3" /> Kết quả thực thi (Runner log)
          </p>
          <CopyButton label="result" copied={copied} onCopy={() => void copy("result", result)} />
        </div>
        <p className="mt-0.5 text-[10px] text-muted-foreground">
          Nội dung Runner trả về (log buffer) — chưa gồm stdout/stderr console của tiến trình.
        </p>
        <pre className="mt-1 max-h-56 overflow-auto whitespace-pre-wrap break-all font-mono text-[11px] leading-relaxed text-stone-700">
          {result ?? "(trống)"}
        </pre>
      </div>

      {params && (
        <div className="rounded-lg border border-stone-200 bg-stone-50 px-2.5 py-2">
          <div className="flex items-center justify-between gap-2">
            <p className="flex items-center gap-1 text-[11px] font-semibold text-stone-600">
              Tham số lần chạy (đã che secret)
            </p>
            <CopyButton label="params" copied={copied} onCopy={() => void copy("params", log.parametersSnapshot)} />
          </div>
          <pre className="mt-1 max-h-40 overflow-auto whitespace-pre-wrap break-all font-mono text-[11px] leading-relaxed text-stone-600">
            {params}
          </pre>
        </div>
      )}
    </div>
  );
}

function CopyButton({ label, copied, onCopy }: { label: string; copied: string | null; onCopy: () => void }) {
  return (
    <button
      type="button"
      title="Sao chép nội dung"
      onClick={onCopy}
      className={cn(
        "inline-flex shrink-0 items-center gap-1 rounded-md border px-1.5 py-0.5 text-[10px] transition",
        copied === label
          ? "border-emerald-200 bg-emerald-50 text-emerald-700"
          : "border-stone-200 bg-white text-stone-500 hover:bg-stone-100",
      )}
    >
      <Copy className="h-3 w-3" /> {copied === label ? "Đã chép" : "Sao chép"}
    </button>
  );
}

/* ------------------------------------------------------------------ */

function SectionTitle({ icon, children }: { icon: React.ReactNode; children: React.ReactNode }) {
  return (
    <p className="mt-3.5 flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-wide text-stone-400">
      {icon}
      {children}
    </p>
  );
}

function InfoIcon({ className }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      className={cn("h-3.5 w-3.5", className)}
    >
      <circle cx="12" cy="12" r="10" />
      <path d="M12 16v-4" />
      <path d="M12 8h.01" />
    </svg>
  );
}

function Info({ label, value, mono }: { label: string; value: string; mono?: boolean }) {
  return (
    <div className="rounded-lg border border-stone-100 bg-stone-50/60 px-2 py-1.5">
      <dt className="text-[10px] uppercase tracking-wide text-stone-400">{label}</dt>
      <dd className={cn("mt-0.5 truncate text-stone-700", mono && "font-mono text-[11px]")} title={value}>
        {value}
      </dd>
    </div>
  );
}
