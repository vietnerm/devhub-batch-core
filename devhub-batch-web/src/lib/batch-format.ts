import { format, formatDistanceToNowStrict, parseISO } from "date-fns";
import { vi } from "date-fns/locale";
import { statusToken } from "./status-token";

/**
 * Server DATETIME columns store UTC wall clock (core Y6 fix — Times.nowUtc).
 * Parsing appends Z so relative times stay correct in any browser timezone;
 * display uses the viewer's local time.
 */
export function parseServerTime(iso: string | null | undefined): Date | null {
  if (!iso) return null;
  try {
    if (iso.includes("+") || iso.endsWith("Z")) return parseISO(iso);
    return parseISO(`${iso}Z`);
  } catch {
    return null;
  }
}

export function fmtDateTime(iso: string | null | undefined): string {
  const d = parseServerTime(iso);
  return d ? format(d, "dd/MM/yyyy HH:mm:ss") : "—";
}

export function fmtShortTime(iso: string | null | undefined): string {
  const d = parseServerTime(iso);
  return d ? format(d, "dd/MM HH:mm:ss") : "—";
}

export function fmtTime(iso: string | null | undefined): string {
  const d = parseServerTime(iso);
  return d ? format(d, "HH:mm:ss") : "—";
}

export function fmtRelative(iso: string | null | undefined): string {
  const d = parseServerTime(iso);
  if (!d) return "—";
  return formatDistanceToNowStrict(d, { addSuffix: true, locale: vi });
}

export function fmtDuration(ms: number | null | undefined): string {
  if (ms == null) return "—";
  if (ms < 1000) return `${ms}ms`;
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)}s`;
  const minutes = Math.floor(ms / 60_000);
  const seconds = Math.round((ms % 60_000) / 1000);
  return `${minutes}m ${String(seconds).padStart(2, "0")}s`;
}

/** Vietnamese UI labels come from the unified status tokens. */
export function statusVi(status: string | null | undefined): string {
  return statusToken(status).label;
}

/** Pretty-print a parameters JSON string (masked server-side); tolerant of bad JSON. */
export function prettyJson(raw: string | null | undefined): string | null {
  if (!raw) return null;
  try {
    return JSON.stringify(JSON.parse(raw), null, 2);
  } catch {
    return raw;
  }
}

/** Short run id for display: keep the wall-clock prefix + a few hex chars. */
export function shortRunId(runId: string | null | undefined): string {
  if (!runId) return "—";
  return runId.length > 18 ? `${runId.slice(0, 18)}…` : runId;
}
