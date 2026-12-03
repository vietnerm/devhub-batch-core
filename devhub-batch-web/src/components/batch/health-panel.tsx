"use client";

import { Activity, HeartPulse, Loader2, Sparkles } from "lucide-react";
import { cn } from "@/lib/utils";
import { fmtDuration, fmtRelative } from "@/lib/batch-format";
import type { TaskHealth } from "@/lib/batch-types";
import { healthLevel, HEALTH_LEVEL_CHIP, HEALTH_LEVEL_DOT, healthLevelKey } from "@/lib/health";
import { useI18n, type I18nKey } from "@/lib/i18n";
import { statusToken } from "@/lib/status-token";

/**
 * Health breakdown ("Chẩn đoán trước khi hỏng"): score 0–100 + level + các
 * yếu tố (success rate, thời lượng TB, chậm dần, lần lỗi gần nhất) + gợi ý
 * hành động. Badge rút gọn (HealthBadge) cũng được task card dùng.
 */

type T = ReturnType<typeof useI18n>["t"];

/** Map machine code → i18n; unknown codes fall back to the server message. */
function i18nSuggestion(t: T, code: string, fallback: string): string {
  if (code === "DURATION_SLOWDOWN") {
    const pctMatch = /~(\d+)%/.exec(fallback);
    return t(`health.suggestion.${code}` as I18nKey, { pct: pctMatch ? pctMatch[1] : "?" });
  }
  return t(`health.suggestion.${code}` as I18nKey);
}

export function HealthBadge({ score, level, compact }: {
  score: number | null;
  level: string | null;
  compact?: boolean;
}) {
  const { t } = useI18n();
  const lvl = healthLevel(level);
  return (
    <span
      title={t("health.badge.title", { score: score ?? "—", level: t(healthLevelKey(lvl)) })}
      className={cn(
        "inline-flex items-center gap-1 rounded-md border px-1.5 py-0.5 text-[10px] font-medium",
        HEALTH_LEVEL_CHIP[lvl],
      )}
    >
      <span className={cn("inline-block h-1.5 w-1.5 rounded-full", HEALTH_LEVEL_DOT[lvl])} />
      {score === null ? "—" : compact ? score : `${score} · ${t(healthLevelKey(lvl))}`}
    </span>
  );
}

export function HealthPanel({ health, loading, error }: {
  health: TaskHealth | null;
  loading: boolean;
  error: Error | null;
}) {
  const { t } = useI18n();
  return (
    <div className="rounded-xl border border-stone-200/80 bg-stone-50/50 px-3 py-2.5">
      <div className="flex items-center justify-between">
        <p className="flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-wide text-stone-500">
          <HeartPulse className="h-3.5 w-3.5 text-sky-600" />
          {t("health.title")}
        </p>
        {loading && <Loader2 className="h-3 w-3 animate-spin text-stone-400" />}
      </div>

      {error ? (
        <p className="mt-1.5 text-xs text-red-600">{t("health.loadFailed")}</p>
      ) : !loading && !health ? (
        <p className="mt-1.5 text-[11px] leading-relaxed text-muted-foreground">{t("health.noData")}</p>
      ) : health ? (
        <HealthBody health={health} />
      ) : (
        <div className="mt-2 h-10 rounded-lg bg-stone-100 animate-pulse" />
      )}
    </div>
  );
}

function HealthBody({ health }: { health: TaskHealth }) {
  const { t } = useI18n();
  const lvl = healthLevel(health.level);
  const f = health.factors;

  // Chưa có lần chạy terminal nào: hướng dẫn thay vì số liệu giả.
  if (health.score === null) {
    return (
      <p className="mt-1.5 text-[11px] leading-relaxed text-muted-foreground">{t("health.noData")}</p>
    );
  }

  return (
    <div className="mt-1.5">
      {/* Score + level */}
      <div className="flex items-center gap-2">
        <span
          className={cn(
            "inline-flex items-center gap-1.5 rounded-lg border px-2 py-1 text-xs font-semibold",
            HEALTH_LEVEL_CHIP[lvl],
          )}
        >
          <span className={cn("inline-block h-2 w-2 rounded-full", HEALTH_LEVEL_DOT[lvl])} />
          {health.score !== null ? `${health.score}/100 · ${t(healthLevelKey(lvl))}` : t(healthLevelKey(lvl))}
        </span>
        <span className="text-[10px] leading-tight text-stone-400">{t("health.scoreRange")}</span>
      </div>

      {/* Last-10-runs strip is rendered from the inspector's own recentLogs;
          factors below come from the health payload. */}
      <dl className="mt-2 grid grid-cols-2 gap-1.5 text-[11px]">
        <Field label={t("health.factors.successRate")} value={`${Math.round(f.successRatePct)}%`} />
        <Field label={t("health.factors.runsWindow")} value={String(f.runsWindow)} />
        <Field
          label={t("health.factors.avgDuration")}
          value={f.avgDurationMs !== null ? fmtDuration(f.avgDurationMs) : "—"}
        />
        <Field
          label={t("health.factors.slowdown")}
          value={
            f.durationSlowdownPct === null
              ? "—"
              : f.durationSlowdownPct > 0
                ? `+${f.durationSlowdownPct}%`
                : "0%"
          }
          tone={f.durationSlowdownPct !== null && f.durationSlowdownPct > 30 ? "text-red-600" : undefined}
        />
        <Field
          label={t("health.factors.lastFailure")}
          value={f.lastFailureAt ? fmtRelative(f.lastFailureAt) : "—"}
          wide
        />
      </dl>

      {/* Suggestions */}
      <ul className="mt-2 space-y-1">
        {health.suggestions.map((suggestion) => (
          <li
            key={suggestion.code}
            className={cn(
              "flex items-start gap-1.5 rounded-lg border px-2 py-1.5 text-[11px] leading-snug",
              suggestion.code === "ALL_GOOD"
                ? "border-emerald-200 bg-emerald-50 text-emerald-800"
                : "border-amber-200 bg-amber-50 text-amber-800",
            )}
          >
            {suggestion.code === "ALL_GOOD" ? (
              <Sparkles className="mt-0.5 h-3 w-3 shrink-0" />
            ) : (
              <Activity className="mt-0.5 h-3 w-3 shrink-0" />
            )}
            <span>
              {i18nSuggestion(t, suggestion.code, suggestion.message)}
            </span>
          </li>
        ))}
      </ul>
    </div>
  );
}

function Field({ label, value, wide, tone }: {
  label: string;
  value: string;
  wide?: boolean;
  tone?: string;
}) {
  return (
    <div className={cn("rounded-lg border border-stone-100 bg-white px-2 py-1.5", wide && "col-span-2")}>
      <dt className="text-[10px] uppercase tracking-wide text-stone-400">{label}</dt>
      <dd className={cn("mt-0.5 font-medium text-stone-700", tone)}>{value}</dd>
    </div>
  );
}

/** Mini run-strip from the inspector's recent logs (newest first).
 *  `title` truyền từ caller qua i18n — component này đứng ngoài provider t(). */
export function RunStrip({ statuses, title }: { statuses: string[]; title?: string }) {
  if (statuses.length === 0) return null;
  return (
    <div className="mt-2 flex items-center gap-1" title={title ?? "10 lần chạy gần nhất"}>
      {statuses.slice(0, 10).map((status, index) => (
        <span
          key={index}
          title={`${statusToken(status).label} (${status})`}
          className={cn("inline-block h-2 w-4 rounded-sm", statusToken(status).dot)}
        />
      ))}
    </div>
  );
}
