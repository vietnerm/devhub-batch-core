"use client";

import { useCallback, useEffect, useState } from "react";
import { Database, Loader2, RefreshCw, ShieldAlert } from "lucide-react";
import { cn } from "@/lib/utils";
import { api } from "@/lib/batch-api";
import type { DiagnosticsDbInfo, DiagnosticsSchema } from "@/lib/batch-types";
import { useI18n } from "@/lib/i18n";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";

/**
 * Trang "DBA" của Ops Console: diagnostics cơ sở dữ liệu cho vai trò ADMIN/DBA.
 *
 *  - Thông tin DB: sản phẩm/phiên bản/driver/JDBC URL (đã che secret) + thống
 *    kê Hikari pool.
 *  - Kiểm tra schema: so cột thực tế với cột repository mong đợi (cùng nguồn
 *    với SchemaDiagnostics log lúc startup) — DB thiếu migration sẽ được gọi
 *    tên cụ thể thay vì 500 chung.
 *
 * Chỉ đọc, tự làm mới mỗi 30s + nút làm mới ngay. Backend vẫn tự kiểm tra
 * quyền (@PreAuthorize) — gate VIEWER ở đây chỉ để không gọi API vô ích.
 */
const REFRESH_MS = 30_000;

function InfoRow({ label, value, mono = false }: { label: string; value: string | null | undefined; mono?: boolean }) {
  return (
    <div className="flex flex-col gap-0.5 py-1 sm:flex-row sm:items-baseline sm:gap-3">
      <span className="w-44 shrink-0 text-xs text-muted-foreground">{label}</span>
      <span className={cn("break-all text-xs text-stone-700", mono && "font-mono")}>
        {value == null || value === "" ? "—" : value}
      </span>
    </div>
  );
}

export function DBAPanel({ role }: { role: string }) {
  const { t } = useI18n();
  const [schema, setSchema] = useState<DiagnosticsSchema | null>(null);
  const [dbInfo, setDbInfo] = useState<DiagnosticsDbInfo | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const fetchData = useCallback(() => {
    // Mọi setState nằm trong promise callbacks — không gọi sync trong effect
    // body (React 19 rule react-hooks/set-state-in-effect).
    Promise.resolve()
      .then(() => setLoading(true))
      .then(() =>
        Promise.all([
          api<DiagnosticsSchema>("/api/diagnostics/schema"),
          api<DiagnosticsDbInfo>("/api/diagnostics/dbinfo"),
        ]),
      )
      .then(([s, i]) => {
        setSchema(s);
        setDbInfo(i);
        setError(null);
      })
      .catch((e: unknown) => {
        setError(e instanceof Error ? e.message : t("dba.error"));
      })
      .finally(() => setLoading(false));
  }, [t]);

  useEffect(() => {
    if (role !== "ADMIN" && role !== "DBA") return;
    fetchData();
    const timer = setInterval(fetchData, REFRESH_MS);
    return () => clearInterval(timer);
  }, [role, fetchData]);

  if (role !== "ADMIN" && role !== "DBA") {
    return (
      <div className="mx-auto mt-16 flex max-w-md items-start gap-3 rounded-2xl border border-amber-200 bg-amber-50 px-4 py-3">
        <ShieldAlert className="mt-0.5 h-5 w-5 shrink-0 text-amber-600" />
        <p className="text-sm text-amber-800">{t("dba.access.denied")}</p>
      </div>
    );
  }

  return (
    <div className="mx-auto w-full max-w-[1200px] space-y-4 px-4 py-5 md:px-8">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h1 className="flex items-center gap-2 text-lg font-semibold text-stone-800">
            <Database className="h-5 w-5 text-sky-600" /> {t("dba.title")}
          </h1>
          <p className="text-xs text-muted-foreground">{t("dba.subtitle")}</p>
        </div>
        <Button variant="outline" size="sm" className="h-8 rounded-lg" onClick={fetchData} disabled={loading}>
          {loading ? <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="mr-1.5 h-3.5 w-3.5" />}
          {t("dba.refresh")}
        </Button>
      </div>

      <p className="rounded-lg border border-stone-200 bg-white px-3 py-2 text-[11px] text-stone-500">
        {t("dba.readonly")}
      </p>

      {error && (
        <div className="rounded-xl border border-red-200 bg-red-50 px-3 py-2.5 text-sm text-red-700">
          {t("dba.error")}: {error}
        </div>
      )}

      {/* Thông tin DB + pool */}
      <Card className="rounded-2xl border-stone-200">
        <CardHeader className="pb-2">
          <CardTitle className="text-sm">{t("dba.info.title")}</CardTitle>
          <CardDescription className="text-xs">{t("dba.info.subtitle")}</CardDescription>
        </CardHeader>
        <CardContent className="divide-y divide-stone-100 pt-0">
          <InfoRow label={t("dba.info.dbType")} value={dbInfo?.dbType} />
          <InfoRow label={t("dba.info.product")} value={dbInfo?.productName} />
          <InfoRow label={t("dba.info.version")} value={dbInfo?.productVersion} />
          <InfoRow label={t("dba.info.driver")} value={dbInfo ? `${dbInfo.driverName ?? "—"} ${dbInfo.driverVersion ?? ""}`.trim() : null} />
          <InfoRow label={t("dba.info.user")} value={dbInfo?.connectionUser} />
          <InfoRow label={t("dba.info.url")} value={dbInfo?.jdbcUrl} mono />
          {dbInfo?.metadataError && (
            <InfoRow label={t("dba.info.error")} value={dbInfo.metadataError} />
          )}
          {dbInfo?.pool && (
            <div className="pt-2">
              <p className="mb-1.5 text-xs font-semibold text-stone-600">
                {t("dba.pool.title")} — {dbInfo.pool.poolName}
              </p>
              <div className="grid grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-6">
                {(
                  [
                    ["activeConnections", t("dba.pool.active")],
                    ["idleConnections", t("dba.pool.idle")],
                    ["totalConnections", t("dba.pool.total")],
                    ["threadsAwaiting", t("dba.pool.awaiting")],
                    ["maxPoolSize", t("dba.pool.max")],
                    ["minIdle", t("dba.pool.min")],
                  ] as const
                ).map(([key, label]) => (
                  <div key={key} className="rounded-lg border border-stone-200 bg-stone-50/60 px-2.5 py-2">
                    <p className="text-[10px] text-muted-foreground">{label}</p>
                    <p className="text-sm font-semibold text-stone-800">{dbInfo.pool![key]}</p>
                  </div>
                ))}
              </div>
            </div>
          )}
        </CardContent>
      </Card>

      {/* Kiểm tra schema */}
      <Card className="rounded-2xl border-stone-200">
        <CardHeader className="pb-2">
          <CardTitle className="text-sm">{t("dba.schema.title")}</CardTitle>
        </CardHeader>
        <CardContent className="pt-0">
          {schema && (
            <div className="space-y-2">
              <div className="flex flex-wrap items-center gap-2">
                <Badge
                  variant="outline"
                  className={cn(
                    "text-[11px]",
                    schema.schemaOk
                      ? "border-emerald-200 bg-emerald-50 text-emerald-700"
                      : "border-red-200 bg-red-50 text-red-700",
                  )}
                >
                  {schema.schemaOk ? t("dba.schema.ok") : t("dba.schema.mismatch")}
                </Badge>
                <span className="text-xs text-muted-foreground">
                  {t("dba.schema.dbType", { dbType: schema.dbType })}
                </span>
              </div>
              {!schema.schemaOk && schema.missingColumns.length > 0 && (
                <div>
                  <p className="mb-1 text-xs font-medium text-red-700">{t("dba.schema.missing")}:</p>
                  <div className="flex flex-wrap gap-1.5">
                    {schema.missingColumns.map((col) => (
                      <span key={col} className="rounded bg-red-50 px-1.5 py-0.5 font-mono text-[11px] text-red-700">
                        {col}
                      </span>
                    ))}
                  </div>
                </div>
              )}
              <p className="text-[11px] leading-relaxed text-stone-500">{schema.guidance}</p>
            </div>
          )}
        </CardContent>
      </Card>
    </div>
  );
}
