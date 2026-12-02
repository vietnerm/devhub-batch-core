/** Shared types mirroring devhub-batch-api DTOs. */

export interface TaskDto {
  id: number;
  functionCode: string | null;
  functionName: string | null;
  taskName: string;
  beanClass: string;
  scheduleType: "ONCE" | "RECURRING" | string;
  cronExpression: string | null;
  scheduledTime: string | null;
  startAt: string | null;
  endAt: string | null;
  timezone: string;
  misfirePolicy: string;
  status: string;
  priority: number;
  description: string | null;
  requeueOnFailure: boolean;
  timeoutSeconds: number;
  attemptCount: number | null;
  maxAttempt: number | null;
  /** Task default parameters (JSON object, secrets masked server-side). */
  parameters: string | null;
  /** Pending/active run request ("Chạy ngay") correlation. */
  lastTriggerId: string | null;
  lastTriggerType: "MANUAL" | "SCHEDULED" | string | null;
  lastTriggerAt: string | null;
  lastTriggeredBy: string | null;
  lastTriggerParams: string | null;
  workerId: string | null;
  claimedAt: string | null;
  lastRunAt: string | null;
  nextRunAt: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface TaskPage {
  items: TaskDto[];
  total: number;
  page: number;
  size: number;
}

export interface LogDto {
  id: number;
  taskId: number;
  taskName: string | null;
  workerId: string | null;
  status: string;
  /** Runner output (Runner log buffer + return message) — not raw stdout/stderr. */
  result: string | null;
  errorMessage: string | null;
  executedAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  durationMs: number | null;
  /** Correlation id of the "Chạy ngay" request this log fulfils (null = scheduled run). */
  runId: string | null;
  triggerType: "MANUAL" | "SCHEDULED" | string | null;
  /** Effective parameters of this run (masked server-side). */
  parametersSnapshot: string | null;
}

export interface TaskDetail {
  task: TaskDto;
  recentLogs: LogDto[];
}

export interface LogPage {
  items: LogDto[];
  total: number;
  page: number;
  size: number;
}

/** Response of POST /api/tasks/{id}/trigger — REQUESTED ≠ started. */
export interface TriggerResponse {
  runId: string;
  taskId: number;
  taskName: string;
  status: "REQUESTED" | string;
  receivedAt: string;
  /** One-shot test run: the status the task returns to when the run finishes (null for SCHEDULED). */
  restoreStatus: string | null;
  message: string;
}

/**
 * Statuses the backend accepts for a manual run request.
 * SCHEDULED = regular run-now; the rest = one-shot test run that restores
 * the pre-run status afterwards (never silently re-enables the schedule).
 */
export const RUNNABLE_STATUSES = ["SCHEDULED", "PAUSED", "ERROR", "TIMEOUT", "DEAD"] as const;

export interface WorkerDto {
  workerId: string;
  ownerId: string;
  ownerName: string;
  machineName: string;
  hostname: string;
  privateIp: string;
  publicIp: string;
  osName: string;
  osArch: string;
  javaVersion: string;
  appVersion: string;
  environment: string;
  location: string;
  status: string;
  currentTaskId: number | null;
  currentTaskName: string | null;
  startedAt: string | null;
  lastHeartbeatAt: string | null;
  lastError: string | null;
}

export interface FailureTop {
  taskName: string;
  count: number;
}

export interface StatsSummary {
  tasksByStatus: Record<string, number>;
  runningNow: number;
  workersByStatus: Record<string, number>;
  workersOnline: number;
  executions24h: number;
  success24h: number;
  failed24h: number;
  timeout24h: number;
  successRatePct: number;
  avgDurationMs: number;
  topFailures: FailureTop[];
}

export interface TimelinePoint {
  hour: string;
  success: number;
  failed: number;
  timeout: number;
  total: number;
}

export interface CronCheckResponse {
  valid: boolean;
  message: string;
  scheduleType: string;
  nextRuns: string[];
}

export interface BatchAuth {
  token: string;
  username: string;
  role: "ADMIN" | "VIEWER";
  expiresAt: string;
}

export interface BatchWsEvent {
  type: "log" | "task" | "task_removed" | "workers";
  payload: unknown;
  occurredAt: string;
}

/** Task status values used by the filter dropdown. */
export const TASK_STATUS_FILTERS = [
  "SCHEDULED",
  "RUNNING",
  "PAUSED",
  "ERROR",
  "TIMEOUT",
  "DEAD",
  "STOPPED",
  "COMPLETED",
] as const;
