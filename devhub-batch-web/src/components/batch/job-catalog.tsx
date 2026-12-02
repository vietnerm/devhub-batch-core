"use client";

import { useMemo, useState } from "react";
import Link from "next/link";
import {
  Boxes,
  CalendarPlus,
  FolderTree,
  Loader2,
  Network,
  RefreshCw,
  Search,
  ShieldAlert,
} from "lucide-react";
import { cn } from "@/lib/utils";
import { api } from "@/lib/batch-api";
import { useBatchPolling } from "@/hooks/use-batch-polling";
import { statusToken } from "@/lib/status-token";
import type { JobCatalogResponse, JobDescriptor } from "@/lib/batch-types";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "sonner";

type JobCatalogProps = {
  isAdmin: boolean;
};

type SiteGroup = {
  site: string;
  jobs: number;
  systems: { system: string; jobs: JobDescriptor[] }[];
};

function matchesQuery(job: JobDescriptor, q: string): boolean {
  if (!q) return true;
  const haystack = [
    job.className,
    job.simpleName,
    job.name,
    job.description,
    job.branch.site,
    job.branch.system,
    job.branch.function,
    ...job.params.map((p) => `${p.name} ${p.description}`),
  ]
    .join(" ")
    .toLowerCase();
  return haystack.includes(q);
}

function groupByBranch(jobs: JobDescriptor[]): SiteGroup[] {
  const sites = new Map<string, Map<string, JobDescriptor[]>>();
  for (const job of jobs) {
    const site = job.branch.site || "OTHER";
    const system = job.branch.system || "GEN";
    const systems = sites.get(site) ?? new Map<string, JobDescriptor[]>();
    const list = systems.get(system) ?? [];
    list.push(job);
    systems.set(system, list);
    sites.set(site, systems);
  }
  return [...sites.entries()]
    .map(([site, systems]) => ({
      site,
      jobs: [...systems.values()].reduce((sum, list) => sum + list.length, 0),
      systems: [...systems.entries()]
        .map(([system, list]) => ({
          system,
          jobs: list.sort((a, b) => a.className.localeCompare(b.className)),
        }))
        .sort((a, b) => a.system.localeCompare(b.system)),
    }))
    .sort((a, b) => a.site.localeCompare(b.site));
}

/**
 * "Danh mục Job" — registry quét từ classpath (GET /api/jobs/catalog):
 * mọi batch java đã đăng ký, nhánh site/hệ thống/chức năng suy từ package,
 * tham số khai báo qua @BatchParam, các task đang dùng, và cảnh báo task
 * trỏ tới class không còn tồn tại (orphan).
 */
export function JobCatalog({ isAdmin }: JobCatalogProps) {
  const catalog = useBatchPolling<JobCatalogResponse>(() => api("/api/jobs/catalog"), 15000);
  const [queryInput, setQueryInput] = useState("");
  const [refreshing, setRefreshing] = useState(false);
  const [openUsage, setOpenUsage] = useState<string | null>(null);

  const q = queryInput.trim().toLowerCase();
  const filtered = useMemo(
    () => (catalog.data?.items ?? []).filter((job) => matchesQuery(job, q)),
    [catalog.data, q],
  );
  const grouped = useMemo(() => groupByBranch(filtered), [filtered]);
  const orphans = catalog.data?.orphans ?? [];

  async function rescan() {
    setRefreshing(true);
    try {
      await api("/api/jobs/catalog/refresh", { method: "POST" });
      await catalog.refresh();
      toast.success("Đã quét lại danh mục job từ classpath");
    } catch (e) {
      toast.error(e instanceof Error ? e.message : "Quét lại thất bại");
    } finally {
      setRefreshing(false);
    }
  }

  return (
    <div className="mx-auto w-full max-w-[1600px] px-4 py-6 md:px-8">
      {/* Header */}
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-stone-900">Danh mục Job</h1>
          <p className="mt-1 text-sm text-muted-foreground">
            Toàn bộ batch java chương trình đang có — quét từ classpath{" "}
            <span className="font-mono text-xs">
              {(catalog.data?.basePackages ?? ["com.devhub.batch.api"]).join(", ")}
            </span>
            . Nhánh site → hệ thống → chức năng suy trực tiếp từ package của job.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <Badge variant="outline" className="gap-1.5 border-sky-200 bg-sky-50 text-sky-700">
            <Boxes className="h-3 w-3" /> {catalog.data?.jobCount ?? 0} job
          </Badge>
          {orphans.length > 0 && (
            <Badge variant="outline" className="gap-1.5 border-red-200 bg-red-50 text-red-700">
              <ShieldAlert className="h-3 w-3" /> {orphans.length} task mồ côi
            </Badge>
          )}
          <Button
            variant="outline"
            className="h-9 gap-2 rounded-xl"
            onClick={() => void catalog.refresh()}
            title="Tải lại danh mục (không quét lại classpath)"
          >
            <RefreshCw className="h-3.5 w-3.5" /> Làm mới
          </Button>
          <Button
            className="h-9 gap-2 rounded-xl bg-blue-600 hover:bg-blue-700"
            disabled={!isAdmin || refreshing}
            title={isAdmin ? "Quét lại classpath (sau khi deploy bản mới)" : "Cần quyền ADMIN"}
            onClick={() => void rescan()}
          >
            {refreshing ? <Loader2 className="h-4 w-4 animate-spin" /> : <Search className="h-4 w-4" />}
            Quét lại
          </Button>
        </div>
      </div>

      {/* Orphan warning: schedules pointing at classes that no longer exist */}
      {orphans.length > 0 && (
        <div className="mt-4 rounded-xl border border-red-200 bg-red-50 px-3 py-2.5 text-xs text-red-800">
          <div className="flex items-center gap-2 font-medium">
            <ShieldAlert className="h-3.5 w-3.5" />
            {orphans.length} task trong DB trỏ BEAN_CLASS không còn tồn tại trên classpath —
            schedule này sẽ chạy thất bại khi tới hạn:
          </div>
          <ul className="mt-1.5 space-y-0.5 font-mono text-[11px]">
            {orphans.slice(0, 8).map((o) => (
              <li key={o.taskId}>
                #{o.taskId} {o.taskName} → <span className="text-red-600">{o.missingClass}</span>
              </li>
            ))}
            {orphans.length > 8 && <li>… và {orphans.length - 8} task khác</li>}
          </ul>
        </div>
      )}

      {/* Search */}
      <div className="mt-4 flex items-center gap-2">
        <div className="relative max-w-md flex-1">
          <svg
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            strokeWidth="2"
            className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-stone-400"
          >
            <circle cx="11" cy="11" r="7" />
            <path d="m20 20-3.5-3.5" />
          </svg>
          <Input
            value={queryInput}
            onChange={(e) => setQueryInput(e.target.value)}
            placeholder="Tìm job theo class, tên, mô tả, tham số..."
            className="h-9 rounded-lg pl-8 text-sm"
          />
        </div>
        <span className="text-xs text-muted-foreground">
          {filtered.length}/{catalog.data?.jobCount ?? 0} job
        </span>
      </div>

      {/* Body */}
      <div className="mt-4">
        {catalog.error && !catalog.data ? (
          <div className="flex flex-col items-center gap-2 py-14 text-center">
            <Network className="h-8 w-8 text-red-300" />
            <p className="text-sm font-medium text-red-700">Không tải được danh mục job</p>
            <p className="max-w-md text-xs text-muted-foreground">{catalog.error.message}</p>
            <Button variant="outline" className="mt-1 h-8 gap-1.5 rounded-lg text-xs" onClick={() => void catalog.refresh()}>
              <RefreshCw className="h-3.5 w-3.5" /> Thử tải lại
            </Button>
          </div>
        ) : catalog.loading && !catalog.data ? (
          <div className="space-y-3">
            {Array.from({ length: 5 }).map((_, i) => (
              <Skeleton key={i} className="h-24 rounded-xl" />
            ))}
          </div>
        ) : filtered.length === 0 ? (
          <div className="flex flex-col items-center gap-2 py-14 text-center">
            <Boxes className="h-8 w-8 text-stone-300" />
            <p className="text-sm font-medium text-stone-700">
              {q ? "Không có job nào khớp từ khóa tìm kiếm" : "Chưa quét được job nào"}
            </p>
            <p className="text-xs text-muted-foreground">
              {q
                ? "Thử từ khóa khác (tên class, nhánh, tham số)."
                : "Đặt job class extends Runner dưới package com.devhub.batch.api rồi bấm Quét lại."}
            </p>
          </div>
        ) : (
          <div className="space-y-4">
            {grouped.map((site) => (
              <section key={site.site} className="rounded-2xl border border-stone-200/80 bg-white shadow-sm">
                {/* Site header */}
                <div className="flex items-center gap-2 border-b border-stone-100 px-4 py-2.5">
                  <FolderTree className="h-4 w-4 text-sky-600" />
                  <h2 className="text-sm font-semibold text-stone-800">Nhánh site: {site.site}</h2>
                  <span className="text-xs text-muted-foreground">
                    {site.jobs} job · {site.systems.length} hệ thống
                  </span>
                </div>
                <div className="space-y-4 p-3">
                  {site.systems.map((sys) => (
                    <div key={sys.system}>
                      <p className="mb-2 text-xs font-semibold text-stone-600">
                        Nhánh hệ thống: {sys.system}{" "}
                        <span className="font-normal text-muted-foreground">({sys.jobs.length} job)</span>
                      </p>
                      <div className="grid gap-2 lg:grid-cols-2">
                        {sys.jobs.map((job) => (
                          <JobRow
                            key={job.className}
                            job={job}
                            isAdmin={isAdmin}
                            usageOpen={openUsage === job.className}
                            onToggleUsage={() =>
                              setOpenUsage((prev) => (prev === job.className ? null : job.className))
                            }
                          />
                        ))}
                      </div>
                    </div>
                  ))}
                </div>
              </section>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}

function BranchChip({ label, tone }: { label: string; tone: "site" | "system" | "function" }) {
  const tones = {
    site: "border-sky-200 bg-sky-50 text-sky-700",
    system: "border-teal-200 bg-teal-50 text-teal-700",
    function: "border-violet-200 bg-violet-50 text-violet-700",
  } as const;
  return (
    <Badge variant="outline" className={cn("font-mono text-[10px]", tones[tone])}>
      {label}
    </Badge>
  );
}

function JobRow({
  job,
  isAdmin,
  usageOpen,
  onToggleUsage,
}: {
  job: JobDescriptor;
  isAdmin: boolean;
  usageOpen: boolean;
  onToggleUsage: () => void;
}) {
  return (
    <div className="rounded-xl border border-stone-200/80 bg-white p-3 shadow-sm transition hover:border-sky-200">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0">
          <p className="text-sm font-semibold text-stone-800">{job.name}</p>
          <p className="truncate font-mono text-[11px] text-stone-500" title={job.className}>
            {job.className}
          </p>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          <BranchChip label={job.branch.site} tone="site" />
          <span className="text-[10px] text-stone-300">→</span>
          <BranchChip label={job.branch.system} tone="system" />
          <span className="text-[10px] text-stone-300">→</span>
          <BranchChip label={job.branch.function} tone="function" />
        </div>
      </div>

      {job.description && (
        <p className="mt-1.5 text-xs leading-relaxed text-muted-foreground">{job.description}</p>
      )}

      {/* Declared parameters */}
      {job.paramsDeclared ? (
        <div className="mt-2 overflow-hidden rounded-lg border border-stone-200">
          <table className="w-full text-[11px]">
            <thead>
              <tr className="bg-stone-50 text-left text-stone-500">
                <th className="px-2 py-1 font-medium">Tham số</th>
                <th className="px-2 py-1 font-medium">Kiểu</th>
                <th className="px-2 py-1 font-medium">Mặc định</th>
                <th className="px-2 py-1 font-medium">Ghi chú</th>
              </tr>
            </thead>
            <tbody className="text-stone-700">
              {job.params.map((p) => (
                <tr key={p.name} className="border-t border-stone-100">
                  <td className="px-2 py-1 font-mono">
                    {p.name}
                    {p.required && <span className="ml-1 text-red-500" title="Bắt buộc">*</span>}
                  </td>
                  <td className="px-2 py-1 text-stone-500">{p.type}</td>
                  <td className="px-2 py-1 font-mono text-stone-600">
                    {p.masked ? "***MASKED***" : p.defaultValue || "—"}
                  </td>
                  <td className="px-2 py-1 text-muted-foreground">{p.description}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : (
        <p className="mt-2 text-[11px] text-muted-foreground">
          Tham số: JSON tự do theo contract TaskParams (job chưa khai báo @BatchParam).
        </p>
      )}

      {/* Usage + schedule action */}
      <div className="mt-2.5 flex flex-wrap items-center gap-2">
        {job.usage.length > 0 ? (
          <button
            type="button"
            onClick={onToggleUsage}
            className="inline-flex items-center gap-1 rounded-lg border border-stone-200 bg-stone-50 px-2 py-1 text-[11px] font-medium text-stone-700 transition hover:bg-stone-100"
          >
            {job.usage.length} task đang dùng {usageOpen ? "▾" : "▸"}
          </button>
        ) : (
          <span className="rounded-lg border border-dashed border-stone-300 px-2 py-1 text-[11px] text-muted-foreground">
            Chưa có task nào lên lịch
          </span>
        )}
        {usageOpen && (
          <div className="flex flex-wrap gap-1">
            {job.usage.map((u) => (
              <span
                key={u.taskId}
                className="inline-flex items-center gap-1 rounded-md border border-stone-200 px-1.5 py-0.5 font-mono text-[10px] text-stone-600"
              >
                <span className={cn("inline-block h-1.5 w-1.5 rounded-full", usageDot(u.status))} />
                {u.taskName}
              </span>
            ))}
          </div>
        )}
        {isAdmin ? (
          <Link
            href={`/?job=${encodeURIComponent(job.className)}`}
            className="ml-auto inline-flex items-center gap-1.5 rounded-lg bg-blue-600 px-2.5 py-1.5 text-[11px] font-medium text-white transition hover:bg-blue-700"
            title="Mở Job Board với form tạo job prefill từ job này"
          >
            <CalendarPlus className="h-3.5 w-3.5" /> Lên lịch cho job này
          </Link>
        ) : (
          <span className="ml-auto text-[11px] text-muted-foreground" title="Cần quyền ADMIN để lên lịch">
            Cần ADMIN để lên lịch
          </span>
        )}
      </div>
    </div>
  );
}

function usageDot(status: string): string {
  const token = statusToken(status);
  return token.dot ?? "bg-stone-400";
}
