"use client";

import { useCallback, useEffect, useRef, useSyncExternalStore } from "react";
import { toast } from "sonner";
import { api } from "@/lib/batch-api";
import type { WatchlistDetail } from "@/lib/batch-types";
import { translate, useI18n, type I18nKey } from "@/lib/i18n";
import { useBatchPolling } from "./use-batch-polling";

/**
 * Watchlist ("Theo dõi của tôi") — data + mutations + derived in-app alerts.
 *
 *  - Data: GET /api/watchlist/detail poll 10s (widget + pin state nguồn đơn
 *    nhất: task id có trong detail.tasks = đang được pin).
 *  - Mutations: add/remove pin qua POST/DELETE rồi refresh; toasts do caller
 *    wiring (ops-console) để nhất quán pattern với các action khác.
 *  - Alerts: derive client-side từ snapshot (task ERROR/TIMEOUT/DEAD, worker
 *    STALE/OFFLINE, pin thiếu entity) — MVP in-app, không cần bảng alert; key
 *    gồm cả trạng thái + mốc thời gian để fail lần mới → cảnh báo mới.
 *  - Read state: localStorage qua external store (không hydration mismatch).
 */

export type WatchlistAlert = {
  /** Stable key — includes the anomaly instant so a NEW failure re-alerts. */
  key: string;
  kind: "TASK_DOWN" | "WORKER_DOWN" | "MISSING_TASK" | "MISSING_WORKER";
  entityId: string;
  titleKey: I18nKey;
  titleVars: Record<string, string>;
  descKey?: I18nKey;
  descVars?: Record<string, string>;
  at: string | null;
};

const DOWN_TASK_STATUSES = new Set(["ERROR", "TIMEOUT", "DEAD"]);
const DOWN_WORKER_STATUSES = new Set(["STALE", "OFFLINE"]);

/** Pure derivation — exported for tests. */
export function deriveAlerts(detail: WatchlistDetail | null): WatchlistAlert[] {
  if (!detail) return [];
  const alerts: WatchlistAlert[] = [];

  for (const task of detail.tasks) {
    if (DOWN_TASK_STATUSES.has(task.status)) {
      const at = task.lastRunAt ?? detail.generatedAt;
      alerts.push({
        key: `TASK_DOWN:${task.id}:${task.status}:${at}`,
        kind: "TASK_DOWN",
        entityId: String(task.id),
        titleKey: "bell.taskDown",
        titleVars: { name: task.taskName },
        descKey: "bell.taskDown.desc",
        descVars: { status: task.status, at },
        at,
      });
    }
  }

  for (const worker of detail.workers) {
    if (DOWN_WORKER_STATUSES.has(worker.status)) {
      const at = worker.lastHeartbeatAt ?? detail.generatedAt;
      alerts.push({
        key: `WORKER_DOWN:${worker.workerId}:${worker.status}:${at}`,
        kind: "WORKER_DOWN",
        entityId: worker.workerId,
        titleKey: "bell.workerDown",
        titleVars: { id: worker.workerId },
        descKey: "bell.workerDown.desc",
        descVars: { status: worker.status, at },
        at,
      });
    }
  }

  for (const id of detail.missingTasks) {
    alerts.push({
      key: `MISSING_TASK:${id}`,
      kind: "MISSING_TASK",
      entityId: String(id),
      titleKey: "bell.missing.task",
      titleVars: { id: String(id) },
      descKey: "bell.missing.desc",
      at: detail.generatedAt,
    });
  }

  for (const id of detail.missingWorkers) {
    alerts.push({
      key: `MISSING_WORKER:${id}`,
      kind: "MISSING_WORKER",
      entityId: id,
      titleKey: "bell.missing.worker",
      titleVars: { id },
      descKey: "bell.missing.desc",
      at: detail.generatedAt,
    });
  }

  return alerts;
}

/* --- read-state external store (localStorage) --------------------------- */

const READ_KEY = "devhub-batch.watch-alerts.read";
const EMPTY_READ: ReadonlySet<string> = new Set();
const readListeners = new Set<() => void>();
let readCache: ReadonlySet<string> | undefined;

/** Immutable snapshot — replaced (never mutated) on each change. */
function readSet(): ReadonlySet<string> {
  if (readCache === undefined) {
    try {
      const raw = typeof window === "undefined" ? null : window.localStorage.getItem(READ_KEY);
      const parsed: unknown = raw ? JSON.parse(raw) : [];
      readCache = new Set(Array.isArray(parsed) ? parsed.filter((v): v is string => typeof v === "string") : []);
    } catch {
      readCache = new Set();
    }
  }
  return readCache;
}

function markAllRead(keys: string[]): void {
  const next = new Set(readSet());
  keys.forEach((key) => next.add(key));
  readCache = next;
  if (typeof window !== "undefined") {
    window.localStorage.setItem(READ_KEY, JSON.stringify([...next]));
  }
  readListeners.forEach((listener) => listener());
}

function subscribeRead(listener: () => void): () => void {
  readListeners.add(listener);
  return () => readListeners.delete(listener);
}

export type WatchlistApi = ReturnType<typeof useWatchlist>;

/** Widget poll cadence — snapshot 10s/lần là đủ cho widget "Theo dõi của tôi". */
const WATCHLIST_POLL_MS = 10_000;

export function useWatchlist(enabled: boolean) {
  const { t, lang } = useI18n();

  const detail = useBatchPolling<WatchlistDetail | null>(
    () => (enabled ? api<WatchlistDetail>("/api/watchlist/detail") : Promise.resolve(null)),
    WATCHLIST_POLL_MS,
  );

  const addWatch = useCallback(
    async (entityType: "TASK" | "WORKER", entityId: string) => {
      await api("/api/watchlist", {
        method: "POST",
        body: JSON.stringify({ entityType, entityId }),
      });
      await detail.refresh();
    },
    [detail],
  );

  const removeWatch = useCallback(
    async (entityType: "TASK" | "WORKER", entityId: string) => {
      await api(
        `/api/watchlist?entityType=${encodeURIComponent(entityType)}&entityId=${encodeURIComponent(entityId)}`,
        { method: "DELETE" },
      );
      await detail.refresh();
    },
    [detail],
  );

  const alerts = deriveAlerts(detail.data);

  const readKeys = useSyncExternalStore(subscribeRead, readSet, () => EMPTY_READ);
  const unreadAlerts = alerts.filter((alert) => !readKeys.has(alert.key));
  const markRead = useCallback(() => markAllRead(alerts.map((alert) => alert.key)), [alerts]);

  /* One-shot toast per NEW alert key (không re-toast khi polling giữ nguyên
   * snapshot; lần đầu mount không spam với cảnh báo đã tồn tại). */
  const seenKeys = useRef<Set<string> | null>(null);
  useEffect(() => {
    if (!enabled) return;
    if (seenKeys.current === null) {
      // Lần load đầu: gắn mốc seen — không toast lại cảnh báo cũ.
      seenKeys.current = new Set(alerts.map((alert) => alert.key));
      return;
    }
    const fresh = alerts.filter((alert) => !seenKeys.current!.has(alert.key));
    if (fresh.length === 0) return;
    fresh.forEach((alert) => seenKeys.current!.add(alert.key));
    const unread = fresh.filter((alert) => !readSet().has(alert.key));
    unread.slice(0, 3).forEach((alert) => {
      const title = translate(lang, alert.titleKey, alert.titleVars);
      const desc = alert.descKey ? translate(lang, alert.descKey, alert.descVars) : undefined;
      toast.warning(title, { description: desc, duration: 8000 });
    });
  }, [alerts, enabled, lang]);

  return {
    detail: detail.data,
    loading: detail.loading,
    error: detail.error,
    refresh: detail.refresh,
    isTaskWatched: (id: number) => detail.data?.tasks.some((task) => task.id === id) ?? false,
    isWorkerWatched: (id: string) => detail.data?.workers.some((worker) => worker.workerId === id) ?? false,
    addWatch,
    removeWatch,
    alerts,
    unreadAlerts,
    markRead,
    t,
  };
}
