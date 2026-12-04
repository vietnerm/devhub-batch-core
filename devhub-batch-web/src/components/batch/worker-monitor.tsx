"use client";

import { Activity, Pin, PinOff, Radio } from "lucide-react";
import { cn } from "@/lib/utils";
import { fmtRelative } from "@/lib/batch-format";
import type { WorkerDto } from "@/lib/batch-types";
import { useI18n } from "@/lib/i18n";
import { Skeleton } from "@/components/ui/skeleton";

const DOT: Record<string, string> = {
  ONLINE: "bg-emerald-500",
  STALE: "bg-amber-500",
  OFFLINE: "bg-stone-400",
};

const STATUS_HINT: Record<string, string> = {
  ONLINE: "Worker đang heartbeat live từ VM batch",
  STALE: "Mất heartbeat — node có thể đang quá tải hoặc ngắt mạng tạm thời",
  OFFLINE: "Node đã ngắt kết nối (drained hoặc decommissioned)",
};

type WorkerMonitorProps = {
  workers: WorkerDto[];
  loading: boolean;
  /** Worker id đang được pin trong watchlist (optional — trang chỉ xem). */
  isWorkerWatched?: (id: string) => boolean;
  /** Bật/tắt pin worker (optional — undefined ẩn nút). */
  onToggleWatch?: (worker: WorkerDto) => void;
};

export function WorkerMonitor({ workers, loading, isWorkerWatched, onToggleWatch }: WorkerMonitorProps) {
  return (
    <section className="rounded-2xl border border-stone-200/80 bg-white shadow-sm">
      <div className="flex items-center justify-between border-b border-stone-100 px-4 py-3">
        <h2 className="text-xs font-semibold uppercase tracking-wider text-stone-500">
          Worker monitor
        </h2>
        <Radio className="h-3.5 w-3.5 text-stone-400" />
      </div>
      <div className="px-4 pb-1 pt-2">
        <p className="text-sm font-semibold text-stone-800">Scheduler health</p>
      </div>
      <div className="space-y-3 px-4 pb-4 pt-1">
        {loading && !workers.length ? (
          Array.from({ length: 2 }).map((_, i) => (
            <Skeleton key={i} className="h-44 rounded-xl" />
          ))
        ) : workers.length === 0 ? (
          <p className="py-6 text-center text-xs text-muted-foreground">
            Chưa có worker nào đăng ký heartbeat.
          </p>
        ) : (
          workers.map((worker) => (
            <WorkerCard
              key={worker.workerId}
              worker={worker}
              watched={isWorkerWatched?.(worker.workerId)}
              onToggleWatch={onToggleWatch}
            />
          ))
        )}
      </div>
    </section>
  );
}

function WorkerCard({
  worker,
  watched,
  onToggleWatch,
}: {
  worker: WorkerDto;
  watched?: boolean;
  onToggleWatch?: (worker: WorkerDto) => void;
}) {
  const { t } = useI18n();
  const dot = DOT[worker.status] ?? "bg-stone-400";
  return (
    <div className="rounded-xl border border-stone-200/80 bg-white p-3">
      <div className="flex items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-2">
          <span className={cn("inline-block h-2 w-2 shrink-0 rounded-full", dot)} />
          <p className="min-w-0 truncate text-sm font-semibold text-stone-800">{worker.workerId}</p>
        </div>
        {onToggleWatch !== undefined && (
          <button
            type="button"
            title={watched ? t("pin.unwatchWorker") : t("pin.watchWorker")}
            aria-label={watched ? t("pin.unwatchWorker") : t("pin.watchWorker")}
            onClick={() => onToggleWatch(worker)}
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
      </div>
      <p className="mt-1 text-[11px] leading-relaxed text-muted-foreground">
        {STATUS_HINT[worker.status] ?? worker.status}
      </p>
      <dl className="mt-2.5 grid grid-cols-2 gap-1.5 text-[11px]">
        <Field label="Status" value={worker.status} mono />
        <Field label="Heartbeat" value={worker.lastHeartbeatAt ? fmtRelative(worker.lastHeartbeatAt) : "—"} />
        <Field label="Owner" value={worker.ownerName} />
        <Field label="Machine" value={worker.machineName} mono />
        <Field label="Private IP" value={worker.privateIp} mono />
        <Field label="Public IP" value={worker.publicIp} mono />
        <Field label="OS / Arch" value={`${worker.osName}/${worker.osArch}`} />
        <Field label="Jvm" value={worker.javaVersion} mono />
        <Field
          label="Environment"
          value={[worker.environment, worker.location].filter(Boolean).join(" · ")}
          wide
        />
        {worker.currentTaskName && (
          <Field label="Đang chạy" value={worker.currentTaskName} mono wide />
        )}
      </dl>
      {worker.lastError && (
        <p className="mt-2 rounded-lg border border-amber-200 bg-amber-50 px-2 py-1.5 text-[11px] leading-snug text-amber-800">
          <Activity className="mr-1 inline h-3 w-3" />
          {worker.lastError}
        </p>
      )}
    </div>
  );
}

function Field({
  label,
  value,
  mono,
  wide,
}: {
  label: string;
  value: string;
  mono?: boolean;
  wide?: boolean;
}) {
  return (
    <div
      className={cn(
        "rounded-lg border border-stone-100 bg-stone-50/60 px-2 py-1.5",
        wide && "col-span-2",
      )}
    >
      <dt className="text-[10px] uppercase tracking-wide text-stone-400">{label}</dt>
      <dd className={cn("mt-0.5 truncate text-stone-700", mono && "font-mono text-[11px]")}>
        {value || "—"}
      </dd>
    </div>
  );
}
