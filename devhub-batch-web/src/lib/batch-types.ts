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
  /** Job-board branch parsed server-side from BEAN_CLASS (JobTaxonomy — single rule). */
  jobSite: string | null;
  jobSystem: string | null;
  jobFunction: string | null;
  /** Health score 0..100 (null = chưa có lần chạy terminal nào) — list rows only. */
  healthScore: number | null;
  /** HEALTHY | DEGRADED | CRITICAL | UNKNOWN. */
  healthLevel: string | null;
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
  /** ADMIN = toàn quyền; DBA = chỉ diagnostics/DB (trang "DBA"); VIEWER = chỉ xem. */
  role: "ADMIN" | "DBA" | "VIEWER";
  expiresAt: string;
}

/** ADMIN hoặc DBA — nhóm được phép mở trang "DBA" (backend vẫn tự kiểm tra). */
export function canSeeDbaConsole(role: string | undefined | null): boolean {
  return role === "ADMIN" || role === "DBA";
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

/* --- Job catalog ("Danh mục Job") --- */

/** site → system → function branch (parsed server-side by JobTaxonomy). */
export interface JobBranch {
  site: string;
  system: string;
  function: string;
}

/** Declared parameter spec from @BatchParam on the job class. */
export interface JobParamSpec {
  name: string;
  type: string;
  required: boolean;
  defaultValue: string;
  masked: boolean;
  description: string;
}

/** A scheduled task that uses this job class. */
export interface JobUsage {
  taskId: number;
  taskName: string;
  status: string;
}

/** One discoverable batch job (Runner subclass found by the classpath scan). */
export interface JobDescriptor {
  className: string;
  simpleName: string;
  name: string;
  description: string;
  branch: JobBranch;
  params: JobParamSpec[];
  paramsDeclared: boolean;
  usage: JobUsage[];
}

/** Task pointing at a BEAN_CLASS that no longer exists on the classpath. */
export interface OrphanTask {
  taskId: number;
  taskName: string;
  missingClass: string;
}

/** Response of GET /api/jobs/catalog. */
export interface JobCatalogResponse {
  generatedAt: string;
  basePackages: string[];
  items: JobDescriptor[];
  orphans: OrphanTask[];
  jobCount: number;
  orphanCount: number;
}

/* --- Task Health Score ("Chẩn đoán trước khi hỏng", /api/tasks/{id}/health) --- */

/** Aggregated factors behind the score. */
export interface HealthFactors {
  runsWindow: number;
  successRatePct: number;
  avgDurationMs: number | null;
  recentAvgDurationMs: number | null;
  olderAvgDurationMs: number | null;
  durationSlowdownPct: number | null;
  lastFailureAt: string | null;
}

/** Actionable hint — code is stable (UI maps to i18n), message is fallback text. */
export interface HealthSuggestion {
  code: string;
  message: string;
}

/** Response of GET /api/tasks/{id}/health. */
export interface TaskHealth {
  taskId: number;
  taskName: string;
  status: string;
  score: number | null;
  level: "HEALTHY" | "DEGRADED" | "CRITICAL" | "UNKNOWN" | string;
  computedAt: string;
  factors: HealthFactors;
  suggestions: HealthSuggestion[];
}

/* --- First-run Setup (/api/setup/*) --- */

/** Response of GET /api/setup/status. */
export interface SetupStatus {
  setupRequired: boolean;
  bootstrapTokenConfigured: boolean;
  setupLocked: boolean;
  profile: string;
}

/* --- Watchlist ("Theo dõi của tôi", /api/watchlist) --- */

/** One pinned row of SYS_USER_WATCHLIST. */
export interface WatchlistItem {
  id: number;
  username: string;
  entityType: "TASK" | "WORKER" | string;
  entityId: string;
  createdAt: string | null;
}

/** Pinned task + health snapshot (last 10 terminal runs). */
export interface TaskWatch {
  id: number;
  taskName: string;
  status: string;
  workerId: string | null;
  lastRunAt: string | null;
  nextRunAt: string | null;
  runsWindow: number;
  successWindow: number;
  successRatePct: number;
  avgDurationMs: number | null;
}

/** Pinned worker + heartbeat snapshot. */
export interface WorkerWatch {
  workerId: string;
  status: string;
  machineName: string;
  lastHeartbeatAt: string | null;
  currentTaskId: number | null;
  currentTaskName: string | null;
}

/** Response of GET /api/watchlist/detail — widget data + missing reporting. */
export interface WatchlistDetail {
  tasks: TaskWatch[];
  workers: WorkerWatch[];
  missingTasks: number[];
  missingWorkers: string[];
  generatedAt: string;
}

/** Response of POST /api/setup/db-test (DbProbe.Result). */
export interface DbTestResult {
  connectable: boolean;
  productName: string | null;
  productVersion: string | null;
  schemaPresent: boolean;
  taskCount: number | null;
  migrationTablePresent: boolean;
  guidance: string | null;
  error: string | null;
}

/* --- Diagnostics cho trang "DBA" (/api/diagnostics/*) --- */

/** Response of GET /api/diagnostics/schema. */
export interface DiagnosticsSchema {
  dbType: string;
  schemaOk: boolean;
  missingColumns: string[];
  guidance: string;
}

/** Thống kê Hikari pool (flowsql dùng HikariCP). */
export interface PoolInfo {
  poolName: string;
  activeConnections: number;
  idleConnections: number;
  totalConnections: number;
  threadsAwaiting: number;
  maxPoolSize: number;
  minIdle: number;
}

/** Response of GET /api/diagnostics/dbinfo. */
export interface DiagnosticsDbInfo {
  dbType: string;
  productName?: string | null;
  productVersion?: string | null;
  driverName?: string | null;
  driverVersion?: string | null;
  connectionUser?: string | null;
  jdbcUrl?: string | null;
  metadataError?: string | null;
  pool?: PoolInfo;
  poolError?: string | null;
}
