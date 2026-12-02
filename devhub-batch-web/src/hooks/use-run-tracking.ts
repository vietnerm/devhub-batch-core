"use client";

import { useCallback, useState } from "react";
import type { LogDto, TaskDto, TriggerResponse } from "@/lib/batch-types";

/**
 * Tracks exactly one "Chạy ngay" request from the click to the terminal log,
 * correlated by runId (never "the newest log" — several triggers can overlap).
 *
 * Lifecycle shown to the operator:
 *   REQUESTED → "Đã nhận yêu cầu chạy — đang chờ scheduler"
 *   RUNNING   → "Đang chạy" (worker + thời điểm bắt đầu)
 *   DONE      → SUCCESS / FAILED / TIMEOUT + "Xem log lần chạy này"
 *   SUPERSEDED→ another request replaced this one before it could run
 */

export type RunPhase = "requested" | "running" | "done" | "superseded";

export interface TrackedRun {
  runId: string;
  taskId: number;
  taskName: string;
  receivedAt: string;
}

export interface RunTrackingState extends TrackedRun {
  phase: RunPhase;
  workerId: string | null;
  log: LogDto | null;
}

/** Pure derivation so polling/WS refresh paths stay consistent. */
export function deriveRunPhase(tracked: TrackedRun, task: TaskDto, logs: LogDto[]): RunTrackingState {
  const base: RunTrackingState = { ...tracked, phase: "requested", workerId: null, log: null };
  const log = logs.find((l) => l.runId === tracked.runId) ?? null;
  if (log) {
    return { ...base, phase: "done", log };
  }
  if (task.id !== tracked.taskId) return base;
  if (task.lastTriggerId !== tracked.runId) {
    // Another run request (or nothing) replaced this one while pending.
    return { ...base, phase: "superseded" };
  }
  if (task.status === "RUNNING") {
    return { ...base, phase: "running", workerId: task.workerId };
  }
  if (task.status !== "SCHEDULED") {
    // Paused/stopped after the request — the request can no longer be honoured.
    return { ...base, phase: "superseded" };
  }
  return base;
}

export function useRunTracking() {
  const [tracked, setTracked] = useState<TrackedRun | null>(null);

  /** Called after the trigger API answered REQUESTED. */
  const beginTracking = useCallback((response: TriggerResponse) => {
    setTracked({
      runId: response.runId,
      taskId: response.taskId,
      taskName: response.taskName,
      receivedAt: response.receivedAt,
    });
  }, []);

  const stopTracking = useCallback(() => setTracked(null), []);

  return { tracked, beginTracking, stopTracking };
}
