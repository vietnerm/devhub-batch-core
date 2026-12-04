"use client";

import { useCallback, useSyncExternalStore } from "react";

/**
 * Nhẹ i18n cho các tính năng MỚI của console (Watchlist / Health Score /
 * Runbook): dictionary vi/en + store ngoài (localStorage) qua
 * useSyncExternalStore — không cần provider, không hydration mismatch
 * (SSR render vi, client đọc localStorage sau mount).
 *
 * UI hiện có giữ nguyên tiếng Việt hardcoded; chỉ component mới dùng `t()`.
 * Key phẳng, vi là nguồn tham chiếu — test parity đảm bảo en không thiếu key.
 */

export type Lang = "vi" | "en";

const vi = {
  /* Watchlist widget */
  "watchlist.title": "Theo dõi của tôi",
  "watchlist.subtitle": "Task & worker đã pin — cập nhật realtime",
  "watchlist.empty.title": "Chưa có gì trong danh sách theo dõi",
  "watchlist.empty.hint":
    "Bấm icon ghim trên card task hoặc worker để đưa vào đây. Task lỗi, worker mất heartbeat sẽ được cảnh báo.",
  "watchlist.task.nextRun": "Chạy tới",
  "watchlist.task.nextRunPaused": "Tạm dừng — chạy tới",
  "watchlist.task.completedAt": "Hoàn thành lúc",
  "watchlist.task.lastRun": "Chạy gần nhất",
  "watchlist.task.successRate": "Tỷ lệ thành công (10 lần chạy gần nhất)",
  "watchlist.task.successSuffix": "thành công",
  "watchlist.task.avgDuration": "Thời lượng TB",
  "watchlist.task.noRuns": "Chưa có lần chạy nào",
  "watchlist.task.downNote": "Task đang ở trạng thái lỗi — mở task để xem log lần chạy gần nhất.",
  "watchlist.worker.heartbeat": "Heartbeat",
  "watchlist.worker.running": "đang chạy {{task}}",
  "watchlist.worker.idle": "Nhàn rỗi",
  "watchlist.worker.downNote": "Worker mất heartbeat — node có thể quá tải hoặc ngắt mạng.",
  "watchlist.missing.task": "Task #{{id}} không còn tồn tại",
  "watchlist.missing.worker": "Worker {{id}} đã deregister",
  "watchlist.missing.remove": "Gỡ khỏi danh sách",
  "watchlist.error": "Không tải được danh sách theo dõi",

  /* Pin / unwatch buttons */
  "pin.watchTask": "Theo dõi task này",
  "pin.unwatchTask": "Bỏ theo dõi task này",
  "pin.watchWorker": "Theo dõi worker này",
  "pin.unwatchWorker": "Bỏ theo dõi worker này",
  "pin.adminOnlyView": "Xem chi tiết task",

  /* Notification bell */
  "bell.title": "Cảnh báo theo dõi",
  "bell.empty": "Không có cảnh báo nào — mọi thứ đang ổn",
  "bell.markAllRead": "Đọc hết",
  "bell.unreadCount": "{{count}} cảnh báo mới",
  "bell.taskDown": "Task {{name}} đang lỗi",
  "bell.taskDown.desc": "Trạng thái {{status}} — lần chạy gần nhất {{at}}",
  "bell.workerDown": "Worker {{id}} mất kết nối",
  "bell.workerDown.desc": "Trạng thái {{status}} — heartbeat {{at}}",
  "bell.missing.task": "Task #{{id}} đã bị xóa khỏi hệ thống",
  "bell.missing.worker": "Worker {{id}} đã deregister",
  "bell.missing.desc": "Bỏ pin để gỡ khỏi danh sách theo dõi",

  /* Toasts (ops-console wiring) */
  "toast.watchAdded": "Đã thêm vào danh sách theo dõi",
  "toast.watchAdded.desc": "Widget “Theo dõi của tôi” trên dashboard sẽ cập nhật entity này.",
  "toast.watchRemoved": "Đã bỏ theo dõi",
  "toast.watchAddFailed": "Không thể thêm theo dõi",
  "toast.watchRemoveFailed": "Không thể bỏ theo dõi",

  /* Task Health Score */
  "health.title": "Sức khỏe task",
  "health.badge.title": "Điểm sức khỏe {{score}}/100 — {{level}}",
  "health.level.HEALTHY": "Khỏe mạnh",
  "health.level.DEGRADED": "Suy giảm",
  "health.level.CRITICAL": "Nghiêm trọng",
  "health.level.UNKNOWN": "Chưa có dữ liệu",
  "health.noData": "Task chưa có lần chạy terminal nào — điểm sức khỏe xuất hiện sau lần chạy đầu.",
  "health.factors.successRate": "Tỷ lệ thành công",
  "health.factors.avgDuration": "Thời lượng TB",
  "health.factors.slowdown": "Chậm dần so với nền cũ",
  "health.factors.lastFailure": "Lần lỗi gần nhất",
  "health.factors.runsWindow": "Lần chạy phân tích (tối đa 10)",
  "health.recentRunsTitle": "10 lần chạy gần nhất",
  "health.suggestion.STATUS_ERROR": "Task đang ở trạng thái lỗi — xử lý nguyên nhân rồi dùng “Kích hoạt lại lịch” để quay về SCHEDULED.",
  "health.suggestion.HIGH_FAILURE_RATE": "Tỷ lệ thất bại cao — mở log các lần chạy FAILED gần nhất để tìm nguyên nhân.",
  "health.suggestion.DURATION_SLOWDOWN": "Thời gian chạy tăng {{pct}}% so với nền cũ — kiểm tra hiệu năng worker hoặc ngưỡng timeout.",
  "health.suggestion.ALL_GOOD": "Các yếu tố sức khỏe đều trong ngưỡng bình thường.",
  "health.loadFailed": "Không tải được điểm sức khỏe",
  "health.scoreRange": "Thang điểm 0–100: success rate chiếm 80%, độ ổn định thời lượng chạy chiếm 20%.",

  /* Schedule Builder (form tạo/sửa task) */
  "schedule.mode.visual": "Trực quan",
  "schedule.mode.cron": "Cron (nâng cao)",
  "schedule.freq.label": "Tần suất",
  "schedule.freq.DAILY": "Hàng ngày",
  "schedule.freq.WEEKLY": "Hàng tuần — chọn ngày",
  "schedule.freq.MONTHLY": "Hàng tháng — chọn ngày",
  "schedule.time": "Giờ chạy (HH:MM)",
  "schedule.daysOfWeek": "Ngày trong tuần",
  "schedule.daysOfMonth": "Ngày trong tháng",
  "schedule.daysOfMonth.hint": "Nhập danh sách (1, 15), khoảng (1-5) hoặc L = ngày cuối cùng của tháng.",
  "schedule.cron.label": "Biểu thức Cron (6 trường: giây phút giờ ngày tháng thứ)",
  "schedule.cron.syntaxOk": "Cú pháp hợp lệ — planner phía server sẽ tính chính xác lần chạy kế tiếp bên dưới.",
  "schedule.presets.label": "Mẫu lịch có sẵn",
  "schedule.preset.hourly": "Mỗi giờ",
  "schedule.preset.every15": "Mỗi 15 phút",
  "schedule.preset.midnight": "Hàng ngày 00:00",
  "schedule.preset.daily3": "Hàng ngày 03:00",
  "schedule.preset.workday": "Giờ làm việc T2–T6 08:00",
  "schedule.preset.weekly": "Hàng tuần T2 08:00",
  "schedule.preset.monthly": "Hàng tháng ngày 1",
  "schedule.once.title": "Thời gian chạy một lần *",
  "schedule.check.running": "Đang kiểm tra lịch với planner…",
  "schedule.check.valid": "Lịch chạy hợp lệ",
  "schedule.check.invalid": "Lịch chạy không hợp lệ",
  "schedule.preview.tzNote": "Giờ hiển thị theo múi giờ của task: {{tz}}",
  "schedule.preview.monthGrid": "Lịch tháng {{month}} — ngày được tô = có lần chạy sắp tới",

  /* Trang DBA (diagnostics) */
  "dba.title": "Quản trị cơ sở dữ liệu",
  "dba.subtitle": "Diagnostics DB cho vai trò ADMIN/DBA — thông tin kết nối, pool, kiểm tra schema",
  "dba.refresh": "Làm mới",
  "dba.readonly": "Trang chỉ đọc. Vai trò DBA không có quyền tạo/sửa task — quyền ghi thuộc ADMIN.",
  "dba.error": "Không tải được diagnostics",
  "dba.access.denied": "Trang DBA cần vai trò ADMIN hoặc DBA. Bạn đang đăng nhập với vai trò VIEWER — liên hệ admin để được cấp quyền.",
  "dba.info.title": "Thông tin cơ sở dữ liệu",
  "dba.info.subtitle": "Metadata từ connection hiện hành — mật khẩu trong JDBC URL đã được che",
  "dba.info.dbType": "Loại DB",
  "dba.info.product": "Sản phẩm",
  "dba.info.version": "Phiên bản",
  "dba.info.driver": "Driver",
  "dba.info.user": "Kết nối với tư cách",
  "dba.info.url": "JDBC URL",
  "dba.info.error": "Lỗi đọc metadata",
  "dba.pool.title": "Connection pool (Hikari)",
  "dba.pool.active": "Đang dùng",
  "dba.pool.idle": "Nhàn rỗi",
  "dba.pool.total": "Tổng kết nối",
  "dba.pool.awaiting": "Thread đang chờ",
  "dba.pool.max": "Tối đa",
  "dba.pool.min": "Tối thiểu idle",
  "dba.schema.title": "Kiểm tra schema",
  "dba.schema.ok": "Schema khớp mã nguồn",
  "dba.schema.mismatch": "Schema thiếu cột",
  "dba.schema.missing": "Cột thiếu",
  "dba.schema.dbType": "Loại DB: {{dbType}}",
} as const;

export type I18nKey = keyof typeof vi;

const en: Record<I18nKey, string> = {
  /* Watchlist widget */
  "watchlist.title": "My watchlist",
  "watchlist.subtitle": "Pinned tasks & workers — realtime updates",
  "watchlist.empty.title": "Nothing pinned yet",
  "watchlist.empty.hint":
    "Pin a task or worker and it will appear here. Failures and lost heartbeats raise alerts.",
  "watchlist.task.nextRun": "Next run",
  "watchlist.task.nextRunPaused": "Paused — next run",
  "watchlist.task.completedAt": "Completed at",
  "watchlist.task.lastRun": "Last run",
  "watchlist.task.successRate": "Success rate (last 10 runs)",
  "watchlist.task.successSuffix": "success",
  "watchlist.task.avgDuration": "Avg duration",
  "watchlist.task.noRuns": "No runs yet",
  "watchlist.task.downNote": "Task is in an error state — open it to inspect the latest run log.",
  "watchlist.worker.heartbeat": "Heartbeat",
  "watchlist.worker.running": "running {{task}}",
  "watchlist.worker.idle": "Idle",
  "watchlist.worker.downNote": "Worker lost heartbeat — node may be overloaded or disconnected.",
  "watchlist.missing.task": "Task #{{id}} no longer exists",
  "watchlist.missing.worker": "Worker {{id}} deregistered",
  "watchlist.missing.remove": "Remove from list",
  "watchlist.error": "Failed to load the watchlist",

  /* Pin / unwatch buttons */
  "pin.watchTask": "Watch this task",
  "pin.unwatchTask": "Unwatch this task",
  "pin.watchWorker": "Watch this worker",
  "pin.unwatchWorker": "Unwatch this worker",
  "pin.adminOnlyView": "View task details",

  /* Notification bell */
  "bell.title": "Watch alerts",
  "bell.empty": "No alerts — everything looks healthy",
  "bell.markAllRead": "Mark all read",
  "bell.unreadCount": "{{count}} new alerts",
  "bell.taskDown": "Task {{name}} is failing",
  "bell.taskDown.desc": "Status {{status}} — last run {{at}}",
  "bell.workerDown": "Worker {{id}} lost connection",
  "bell.workerDown.desc": "Status {{status}} — heartbeat {{at}}",
  "bell.missing.task": "Task #{{id}} was deleted",
  "bell.missing.worker": "Worker {{id}} deregistered",
  "bell.missing.desc": "Unpin to remove it from the watchlist",

  /* Toasts (ops-console wiring) */
  "toast.watchAdded": "Added to watchlist",
  "toast.watchAdded.desc": "The “My watchlist” widget on the dashboard now tracks this entity.",
  "toast.watchRemoved": "Unwatched",
  "toast.watchAddFailed": "Cannot add to watchlist",
  "toast.watchRemoveFailed": "Cannot unwatch",

  /* Task Health Score */
  "health.title": "Task health",
  "health.badge.title": "Health score {{score}}/100 — {{level}}",
  "health.level.HEALTHY": "Healthy",
  "health.level.DEGRADED": "Degrading",
  "health.level.CRITICAL": "Critical",
  "health.level.UNKNOWN": "No data",
  "health.noData": "No terminal runs yet — the score appears after the first run.",
  "health.factors.successRate": "Success rate",
  "health.factors.avgDuration": "Avg duration",
  "health.factors.slowdown": "Slowdown vs baseline",
  "health.factors.lastFailure": "Last failure",
  "health.factors.runsWindow": "Runs analyzed (max 10)",
  "health.recentRunsTitle": "Last 10 runs",
  "health.suggestion.STATUS_ERROR": "Task is in an error state — fix the cause then use “Reactivate” to return to SCHEDULED.",
  "health.suggestion.HIGH_FAILURE_RATE": "High failure rate — open the recent FAILED logs to find the root cause.",
  "health.suggestion.DURATION_SLOWDOWN": "Run duration increased {{pct}}% vs the old baseline — check worker performance or the timeout.",
  "health.suggestion.ALL_GOOD": "All health factors are within normal thresholds.",
  "health.loadFailed": "Failed to load the health score",
  "health.scoreRange": "Scale 0–100: success rate counts 80%, duration stability counts 20%.",

  /* Schedule Builder (task create/edit form) */
  "schedule.mode.visual": "Visual",
  "schedule.mode.cron": "Cron (advanced)",
  "schedule.freq.label": "Frequency",
  "schedule.freq.DAILY": "Every day",
  "schedule.freq.WEEKLY": "Weekly — pick days",
  "schedule.freq.MONTHLY": "Monthly — pick days",
  "schedule.time": "Run time (HH:MM)",
  "schedule.daysOfWeek": "Days of week",
  "schedule.daysOfMonth": "Days of month",
  "schedule.daysOfMonth.hint": "Enter a list (1, 15), a range (1-5) or L for the last day of the month.",
  "schedule.cron.label": "Cron expression (six fields: sec min hour day month weekday)",
  "schedule.cron.syntaxOk": "Syntax is valid — the server planner computes the exact upcoming runs below.",
  "schedule.presets.label": "Presets",
  "schedule.preset.hourly": "Every hour",
  "schedule.preset.every15": "Every 15 minutes",
  "schedule.preset.midnight": "Daily 00:00",
  "schedule.preset.daily3": "Daily 03:00",
  "schedule.preset.workday": "Weekdays 08:00",
  "schedule.preset.weekly": "Weekly Mon 08:00",
  "schedule.preset.monthly": "Monthly day 1",
  "schedule.once.title": "One-time run time *",
  "schedule.check.running": "Checking schedule with the planner…",
  "schedule.check.valid": "Schedule is valid",
  "schedule.check.invalid": "Invalid schedule",
  "schedule.preview.tzNote": "Times shown in the task timezone: {{tz}}",
  "schedule.preview.monthGrid": "{{month}} — highlighted days have upcoming runs",

  /* DBA page (diagnostics) */
  "dba.title": "Database administration",
  "dba.subtitle": "DB diagnostics for ADMIN/DBA roles — connection info, pool, schema verification",
  "dba.refresh": "Refresh",
  "dba.readonly": "Read-only page. The DBA role cannot create/modify tasks — writes belong to ADMIN.",
  "dba.error": "Failed to load diagnostics",
  "dba.access.denied": "The DBA page requires the ADMIN or DBA role. You are signed in as VIEWER — contact your admin for access.",
  "dba.info.title": "Database info",
  "dba.info.subtitle": "Metadata from the live connection — secrets in the JDBC URL are masked",
  "dba.info.dbType": "DB type",
  "dba.info.product": "Product",
  "dba.info.version": "Version",
  "dba.info.driver": "Driver",
  "dba.info.user": "Connected as",
  "dba.info.url": "JDBC URL",
  "dba.info.error": "Metadata error",
  "dba.pool.title": "Connection pool (Hikari)",
  "dba.pool.active": "Active",
  "dba.pool.idle": "Idle",
  "dba.pool.total": "Total",
  "dba.pool.awaiting": "Threads waiting",
  "dba.pool.max": "Max",
  "dba.pool.min": "Min idle",
  "dba.schema.title": "Schema verification",
  "dba.schema.ok": "Schema matches source",
  "dba.schema.mismatch": "Schema missing columns",
  "dba.schema.missing": "Missing columns",
  "dba.schema.dbType": "DB type: {{dbType}}",
};

const DICTS: Record<Lang, Record<I18nKey, string>> = { vi, en };

/** Exported for the parity test — production code reads via translate(). */
export const DICTIONARIES = DICTS;

const LANG_KEY = "devhub-batch.lang";
const langListeners = new Set<() => void>();
let langCache: Lang | undefined;

function readLang(): Lang {
  if (typeof window === "undefined") return "vi";
  if (langCache === undefined) {
    langCache = window.localStorage.getItem(LANG_KEY) === "en" ? "en" : "vi";
  }
  return langCache;
}

function setStoredLang(lang: Lang): void {
  if (typeof window === "undefined") return;
  window.localStorage.setItem(LANG_KEY, lang);
  langCache = undefined;
  langListeners.forEach((listener) => listener());
}

function subscribeLang(listener: () => void): () => void {
  langListeners.add(listener);
  return () => langListeners.delete(listener);
}

/** Module-level setter (non-React entry point + test reset). */
export function setLang(lang: Lang): void {
  setStoredLang(lang);
}

export function interpolate(template: string, vars?: Record<string, string | number>): string {
  if (!vars) return template;
  return template.replace(/\{\{(\w+)\}\}/g, (match, name: string) =>
    name in vars ? String(vars[name]) : match,
  );
}

export function translate(lang: Lang, key: I18nKey, vars?: Record<string, string | number>): string {
  return interpolate(DICTS[lang][key] ?? DICTS.vi[key] ?? key, vars);
}

/** Client hook — `t` is stable per language change. */
export function useI18n(): { lang: Lang; t: (key: I18nKey, vars?: Record<string, string | number>) => string; setLang: (lang: Lang) => void } {
  const lang = useSyncExternalStore(subscribeLang, readLang, () => "vi" as Lang);
  const t = useCallback((key: I18nKey, vars?: Record<string, string | number>) => translate(lang, key, vars), [lang]);
  const setLang = useCallback((next: Lang) => setStoredLang(next), []);
  return { lang, t, setLang };
}

/** vi | EN pill toggle for the console header. */
export function LanguageToggle({ className }: { className?: string }) {
  const { lang, setLang } = useI18n();
  return (
    <div className={className ?? ""}>
      <div className="flex items-center overflow-hidden rounded-lg border border-stone-200 text-[11px] font-semibold">
        {(["vi", "en"] as Lang[]).map((option) => (
          <button
            key={option}
            type="button"
            aria-pressed={lang === option}
            title={option === "vi" ? "Tiếng Việt" : "English"}
            onClick={() => setLang(option)}
            className={
              lang === option
                ? "bg-sky-600 px-2 py-1 text-white"
                : "bg-white px-2 py-1 text-stone-500 transition hover:bg-stone-50 hover:text-stone-700"
            }
          >
            {option === "vi" ? "VI" : "EN"}
          </button>
        ))}
      </div>
    </div>
  );
}
