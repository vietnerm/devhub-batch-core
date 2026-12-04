/**
 * Presentation tokens for the Task Health Score levels — single source for
 * the badge on task cards and the breakdown panel in the inspector.
 * Score formula lives server-side (HealthScoreService): 80% success rate +
 * 20% duration stability over the last 10 terminal runs.
 */

export type HealthLevel = "HEALTHY" | "DEGRADED" | "CRITICAL" | "UNKNOWN";

export const HEALTH_LEVELS: HealthLevel[] = ["HEALTHY", "DEGRADED", "CRITICAL", "UNKNOWN"];

export function healthLevel(level: string | null | undefined): HealthLevel {
  if (level === "HEALTHY" || level === "DEGRADED" || level === "CRITICAL" || level === "UNKNOWN") {
    return level;
  }
  return "UNKNOWN";
}

/** Badge classes per level (color is never the only signal — label accompanies). */
export const HEALTH_LEVEL_CHIP: Record<HealthLevel, string> = {
  HEALTHY: "border-emerald-200 bg-emerald-50 text-emerald-700",
  DEGRADED: "border-amber-200 bg-amber-50 text-amber-700",
  CRITICAL: "border-red-200 bg-red-50 text-red-700",
  UNKNOWN: "border-stone-300 bg-stone-100 text-stone-600",
};

/** Solid dot per level (compact badge on task cards). */
export const HEALTH_LEVEL_DOT: Record<HealthLevel, string> = {
  HEALTHY: "bg-emerald-500",
  DEGRADED: "bg-amber-500",
  CRITICAL: "bg-red-500",
  UNKNOWN: "bg-stone-400",
};

/** i18n key for a level label. */
export function healthLevelKey(level: HealthLevel) {
  return `health.level.${level}` as const;
}

/** i18n key for a suggestion code — unknown codes fall back to the message. */
export function healthSuggestionKey(code: string) {
  return `health.suggestion.${code}` as const;
}
