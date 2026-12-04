"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import { Loader2 } from "lucide-react";
import { format, parseISO, startOfMonth, endOfMonth, eachDayOfInterval, getDay } from "date-fns";
import { enUS, vi as viLocale } from "date-fns/locale";
import { cn } from "@/lib/utils";
import { api } from "@/lib/batch-api";
import type { CronCheckResponse } from "@/lib/batch-types";
import { useI18n, type I18nKey, type Lang } from "@/lib/i18n";
import {
  buildCron,
  DEFAULT_VISUAL_SPEC,
  describeCron,
  DOW_ORDER,
  DOW_TOGGLE_LABELS,
  parseCron,
  validateCronLocal,
  type VisualFreq,
  type VisualSpec,
} from "@/lib/cron-utils";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { ToggleGroup, ToggleGroupItem } from "@/components/ui/toggle-group";

/**
 * Schedule Builder cho form tạo/sửa task (mẫu 2 chế độ nhập lịch):
 *
 *  - "Trực quan": tần suất (hàng ngày/tuần/tháng) + giờ chạy + nút chọn ngày
 *    trong tuần + ngày trong tháng → sinh cron 6 trường (giây luôn = 0).
 *  - "Cron": nhập trực tiếp biểu thức, kiểm tra cú pháp realtime phía client
 *    (validateCronLocal) và mô tả ngôn ngữ tự nhiên khi có thể.
 *  - Preset lịch phổ biến (mỗi giờ, giờ làm việc T2–T6…) áp 1 click.
 *  - Preview: 5 lần chạy kế tiếp từ /api/cron/check (planner thật phía core,
 *    debounced 400ms) + lưới lịch tháng đánh dấu ngày có lần chạy.
 *
 * ONCE không có cron — chỉ còn ô datetime + preview. Timezone nằm ở form cha
 * (cột bên phải Schedule type), preview ghi chú múi giờ đang áp dụng.
 */

export type ScheduleBuilderProps = {
  scheduleType: "RECURRING" | "ONCE";
  cronExpression: string;
  onCronChange: (expr: string) => void;
  timezone: string;
  scheduledTime: string;
  onScheduledTimeChange: (value: string) => void;
  /** Form bị khóa (task RUNNING hoặc không đủ quyền) — ngưng auto-check. */
  disabled?: boolean;
};

type BuilderMode = "visual" | "advanced";

const PRESETS: { key: string; cron: string }[] = [
  { key: "hourly", cron: "0 0 * * * *" },
  { key: "every15", cron: "0 0/15 * * * *" },
  { key: "midnight", cron: "0 0 0 * * *" },
  { key: "daily3", cron: "0 0 3 * * *" },
  { key: "workday", cron: "0 0 8 * * 1-5" },
  { key: "weekly", cron: "0 0 8 * * 1" },
  { key: "monthly", cron: "0 0 0 1 * *" },
];

const localeOf = (lang: Lang) => (lang === "vi" ? viLocale : enUS);

export function ScheduleBuilder({
  scheduleType,
  cronExpression,
  onCronChange,
  timezone,
  scheduledTime,
  onScheduledTimeChange,
  disabled = false,
}: ScheduleBuilderProps) {
  const { lang, t } = useI18n();
  /* Spec trực quan: derive trực tiếp từ cronExpression khi biểu diễn được
     (preset/prefill từ ngoài tự động đồng bộ); khi cron không parse được
     (bước nhảy, cron tuỳ chỉnh) dùng spec người dùng đang chỉnh. Không dùng
     effect + setState — React 19 lint cấm cascading render. */
  const [lastVisualSpec, setLastVisualSpec] = useState<VisualSpec>(DEFAULT_VISUAL_SPEC);
  const [mode, setMode] = useState<BuilderMode>(parseCron(cronExpression) ? "visual" : "advanced");
  const [check, setCheck] = useState<CronCheckResponse | null>(null);
  const [checking, setChecking] = useState(false);
  const visualSpec = parseCron(cronExpression) ?? lastVisualSpec;

  /* Auto-check debounced (planner thật phía server) cho cả RECURRING và ONCE.
     Mọi setState nằm trong callback của setTimeout/promise — không sync trong
     effect body (React 19 rule react-hooks/set-state-in-effect). */
  useEffect(() => {
    if (disabled) return;
    let cancelled = false;
    const timer = setTimeout(() => {
      const empty =
        scheduleType === "RECURRING" ? !cronExpression.trim() : !scheduledTime;
      if (empty) {
        setCheck(null);
        setChecking(false);
        return;
      }
      setChecking(true);
      void api<CronCheckResponse>("/api/cron/check", {
        method: "POST",
        body: JSON.stringify({
          scheduleType,
          cronExpression: scheduleType === "RECURRING" ? cronExpression : null,
          timezone,
          scheduledTime: scheduleType === "ONCE" && scheduledTime ? `${scheduledTime}:00` : null,
        }),
      })
        .then((response) => {
          if (!cancelled) setCheck(response);
        })
        .catch(() => {
          if (!cancelled) setCheck(null);
        })
        .finally(() => {
          if (!cancelled) setChecking(false);
        });
    }, 400);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [scheduleType, cronExpression, timezone, scheduledTime, disabled]);

  const applyVisual = useCallback(
    (spec: VisualSpec) => {
      setLastVisualSpec(spec);
      onCronChange(buildCron(spec));
    },
    [onCronChange],
  );

  const applyPreset = (preset: { key: string; cron: string }) => {
    const parsed = parseCron(preset.cron);
    if (parsed) setMode("visual"); // spec trực quan derive từ biểu thức mới
    onCronChange(preset.cron);
  };

  function switchMode(next: BuilderMode) {
    if (next === "visual" && !parseCron(cronExpression)) return; // không biểu diễn được → giữ cron
    setMode(next);
  }

  const localCheck = scheduleType === "RECURRING" ? validateCronLocal(cronExpression, lang) : null;
  const description = scheduleType === "RECURRING" ? describeCron(cronExpression, lang) : "";

  /* Dữ liệu lưới lịch tháng hiện tại + tập ngày có lần chạy sắp tới.
     Cột lưới xếp T2→CN: offset = số ô trống trước ngày 1. */
  const monthGrid = useMemo(() => {
    const now = new Date();
    const days = eachDayOfInterval({ start: startOfMonth(now), end: endOfMonth(now) });
    const runDays = new Set(
      (check?.valid ? check.nextRuns : []).map((run) => run.slice(0, 10)),
    );
    const today = format(now, "yyyy-MM-dd");
    const firstDow = getDay(days[0]); // JS: 0=CN
    const offset = firstDow === 0 ? 6 : firstDow - 1;
    return { days, runDays, today, offset };
  }, [check]);

  const locale = localeOf(lang);

  return (
    <div className="space-y-3 rounded-xl border border-stone-200 bg-stone-50/50 p-3">
      {scheduleType === "RECURRING" ? (
        <>
          {/* Chuyển chế độ: Trực quan ↔ Cron */}
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center overflow-hidden rounded-lg border border-stone-300 text-[11px] font-semibold">
              {(
                [
                  ["visual", t("schedule.mode.visual")],
                  ["advanced", t("schedule.mode.cron")],
                ] as const
              ).map(([key, label]) => (
                <button
                  key={key}
                  type="button"
                  aria-pressed={mode === key}
                  onClick={() => switchMode(key)}
                  className={
                    mode === key
                      ? "bg-sky-600 px-2.5 py-1 text-white"
                      : "bg-white px-2.5 py-1 text-stone-500 transition hover:bg-stone-100 hover:text-stone-700"
                  }
                >
                  {label}
                </button>
              ))}
            </div>
            <span className="truncate font-mono text-[11px] text-stone-400">{cronExpression || "— —"}</span>
          </div>

          {mode === "visual" ? (
            <div className="space-y-3">
              <div className="grid gap-3 sm:grid-cols-2">
                <div className="space-y-1.5">
                  <Label>{t("schedule.freq.label")}</Label>
                  <Select
                    value={visualSpec.freq}
                    onValueChange={(v) => applyVisual({ ...visualSpec, freq: v as VisualFreq })}
                  >
                    <SelectTrigger className="w-full">
                      <SelectValue />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem value="DAILY">{t("schedule.freq.DAILY")}</SelectItem>
                      <SelectItem value="WEEKLY">{t("schedule.freq.WEEKLY")}</SelectItem>
                      <SelectItem value="MONTHLY">{t("schedule.freq.MONTHLY")}</SelectItem>
                    </SelectContent>
                  </Select>
                </div>
                <div className="space-y-1.5">
                  <Label htmlFor="visual-time">{t("schedule.time")}</Label>
                  <Input
                    id="visual-time"
                    type="time"
                    value={`${String(visualSpec.hour).padStart(2, "0")}:${String(visualSpec.minute).padStart(2, "0")}`}
                    onChange={(e) => {
                      const [h, m] = e.target.value.split(":");
                      applyVisual({
                        ...visualSpec,
                        hour: Math.min(23, Math.max(0, Number(h) || 0)),
                        minute: Math.min(59, Math.max(0, Number(m) || 0)),
                      });
                    }}
                  />
                </div>
              </div>

              {visualSpec.freq === "WEEKLY" && (
                <div className="space-y-1.5">
                  <Label>{t("schedule.daysOfWeek")}</Label>
                  <ToggleGroup
                    type="multiple"
                    variant="outline"
                    className="flex flex-wrap justify-start gap-1"
                    value={visualSpec.daysOfWeek.map(String)}
                    onValueChange={(values) =>
                      applyVisual({ ...visualSpec, daysOfWeek: values.map(Number) })
                    }
                  >
                    {DOW_ORDER.map((dow) => (
                      <ToggleGroupItem key={dow} value={String(dow)} className="h-8 rounded-lg px-2.5 text-xs">
                        {DOW_TOGGLE_LABELS[lang][dow]}
                      </ToggleGroupItem>
                    ))}
                  </ToggleGroup>
                </div>
              )}

              {visualSpec.freq === "MONTHLY" && (
                <div className="space-y-1.5">
                  <Label htmlFor="visual-dom">{t("schedule.daysOfMonth")}</Label>
                  <Input
                    id="visual-dom"
                    value={visualSpec.daysOfMonth}
                    onChange={(e) => applyVisual({ ...visualSpec, daysOfMonth: e.target.value })}
                    placeholder="1, 15 hoặc 1-5; L = cuối tháng"
                    className="font-mono"
                  />
                  <p className="text-[11px] text-muted-foreground">{t("schedule.daysOfMonth.hint")}</p>
                </div>
              )}
            </div>
          ) : (
            <div className="space-y-1.5">
              <Label htmlFor="advanced-cron">{t("schedule.cron.label")}</Label>
              <Input
                id="advanced-cron"
                value={cronExpression}
                onChange={(e) => onCronChange(e.target.value)}
                placeholder="0 0 3 * * *"
                className={cn("font-mono", localCheck && !localCheck.ok && "border-red-300 focus-visible:ring-red-200")}
              />
              {localCheck && !localCheck.ok && (
                <p className="text-[11px] font-medium text-red-600">{localCheck.error}</p>
              )}
              {localCheck && localCheck.ok && (
                <p className="text-[11px] text-stone-500">{t("schedule.cron.syntaxOk")}</p>
              )}
            </div>
          )}

          {/* Mô tả ngôn ngữ tự nhiên (khi biểu diễn được) */}
          {description && (
            <p className="rounded-lg bg-sky-50 px-2.5 py-1.5 text-xs font-medium text-sky-800">
              {description}
            </p>
          )}

          {/* Preset lịch phổ biến */}
          <div className="space-y-1.5">
            <p className="text-[11px] font-semibold text-stone-500">{t("schedule.presets.label")}</p>
            <div className="flex flex-wrap gap-1.5">
              {PRESETS.map((preset) => (
                <button
                  key={preset.key}
                  type="button"
                  onClick={() => applyPreset(preset)}
                  className={cn(
                    "rounded-full border px-2.5 py-1 text-[11px] transition",
                    cronExpression === preset.cron
                      ? "border-sky-300 bg-sky-50 text-sky-700"
                      : "border-stone-300 bg-white text-stone-600 hover:border-sky-200 hover:text-sky-700",
                  )}
                >
                  {t(`schedule.preset.${preset.key}` as I18nKey)}
                </button>
              ))}
            </div>
          </div>
        </>
      ) : (
        <div className="space-y-1.5">
          <Label htmlFor="scheduledTime">{t("schedule.once.title")}</Label>
          <Input
            id="scheduledTime"
            type="datetime-local"
            value={scheduledTime}
            onChange={(e) => onScheduledTimeChange(e.target.value)}
          />
        </div>
      )}

      {/* Preview: trạng thái kiểm tra + 5 lần chạy tới + lưới tháng */}
      {(checking || check) && (
        <div
          className={cn(
            "rounded-xl border px-3 py-2.5 text-sm",
            checking
              ? "border-stone-200 bg-white"
              : check?.valid
                ? "border-teal-200 bg-teal-50/70"
                : "border-red-200 bg-red-50",
          )}
        >
          {checking ? (
            <p className="flex items-center gap-2 text-xs text-stone-500">
              <Loader2 className="h-3.5 w-3.5 animate-spin" /> {t("schedule.check.running")}
            </p>
          ) : check?.valid ? (
            <>
              <p className="font-medium text-teal-800">
                {t("schedule.check.valid")} ({check.scheduleType})
              </p>
              {check.nextRuns.length > 0 && (
                <ul className="mt-1 space-y-0.5 text-xs text-teal-700">
                  {check.nextRuns.map((run) => (
                    <li key={run} className="flex items-baseline gap-2">
                      <span className="font-mono">{format(parseISO(run), "HH:mm:ss")}</span>
                      <span>{format(parseISO(run), "EEEE, dd/MM/yyyy", { locale })}</span>
                    </li>
                  ))}
                </ul>
              )}
              <p className="mt-1 text-[11px] text-teal-600/80">
                {t("schedule.preview.tzNote", { tz: timezone })}
              </p>
              {/* Lưới lịch tháng hiện tại — chấm = ngày có lần chạy */}
              <div className="mt-2 border-t border-teal-100 pt-2">
                <p className="text-[11px] text-teal-700">
                  {t("schedule.preview.monthGrid", {
                    month: format(new Date(), "MM/yyyy"),
                  })}
                </p>
                <div className="mt-1.5 grid grid-cols-7 gap-y-1 text-center text-[10px] leading-none">
                  {DOW_ORDER.map((dow) => (
                    <span key={`hd-${dow}`} className="font-semibold text-stone-400">
                      {DOW_TOGGLE_LABELS[lang][dow]}
                    </span>
                  ))}
                  {Array.from({ length: monthGrid.offset }, (_, i) => (
                    <span key={`blank-${i}`} />
                  ))}
                  {monthGrid.days.map((day) => {
                    const key = format(day, "yyyy-MM-dd");
                    const hasRun = monthGrid.runDays.has(key);
                    const isToday = key === monthGrid.today;
                    return (
                      <span
                        key={key}
                        className={cn(
                          "mx-auto flex h-5 w-5 items-center justify-center rounded-full",
                          hasRun && "bg-teal-600 font-semibold text-white",
                          !hasRun && isToday && "ring-1 ring-stone-400",
                          !hasRun && !isToday && "text-stone-500",
                        )}
                      >
                        {day.getDate()}
                      </span>
                    );
                  })}
                </div>
              </div>
            </>
          ) : (
            <p className="text-red-700">{check?.message || t("schedule.check.invalid")}</p>
          )}
        </div>
      )}
    </div>
  );
}
