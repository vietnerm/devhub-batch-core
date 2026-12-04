"use client";

import { useEffect, useState, useSyncExternalStore, type ReactNode } from "react";
import Link from "next/link";
import { Loader2, LogOut, Workflow } from "lucide-react";
import { cn } from "@/lib/utils";
import { clearAuth, subscribeAuth, authSnapshot, fetchSetupStatus } from "@/lib/batch-api";
import {
  connectBatchEvents,
  disconnectBatchEvents,
  onSocketStatus,
  type SocketStatus,
} from "@/lib/batch-events";
import type { BatchAuth, SetupStatus } from "@/lib/batch-types";
import { canSeeDbaConsole } from "@/lib/batch-types";
import { LanguageToggle } from "@/lib/i18n";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { ChangePasswordDialog } from "./change-password-dialog";
import { LoginGate } from "./login-gate";
import { SetupGate } from "./setup-gate";

export type ConsolePage = "board" | "catalog" | "dba";

/** What a console page gets from the shared chrome. */
export type ChromeContext = {
  auth: BatchAuth;
  socketStatus: SocketStatus;
};

const NAV_TABS: { key: ConsolePage; href: string; label: string; dbaOnly: boolean }[] = [
  { key: "board", href: "/", label: "Job Board", dbaOnly: false },
  { key: "catalog", href: "/jobs", label: "Danh mục Job", dbaOnly: false },
  // Menu DBA: diagnostics cơ sở dữ liệu — chỉ ADMIN/DBA thấy tab (backend
  // vẫn tự kiểm tra quyền từng endpoint; tab chỉ là điều hướng).
  { key: "dba", href: "/dba", label: "DBA", dbaOnly: true },
];

/**
 * Shared chrome for both console pages ("Job Board" và "Danh mục Job"):
 * auth gate + WebSocket bridge + top bar with the page nav live here ONCE.
 * Pages receive { auth, socketStatus } via render prop (both client-side —
 * never pass functions across the server/client boundary).
 */
export default function ConsoleChrome({
  active,
  children,
}: {
  active: ConsolePage;
  children: (ctx: ChromeContext) => ReactNode;
}) {
  // Reads localStorage via an external store — no hydration mismatch and no
  // setState-in-effect (React 19 lint rules).
  const auth = useSyncExternalStore(subscribeAuth, authSnapshot, () => null);
  const [socketStatus, setSocketStatus] = useState<SocketStatus>("offline");

  useEffect(() => onSocketStatus(setSocketStatus), []);

  const token = auth?.token;
  useEffect(() => {
    if (!token) return;
    connectBatchEvents(token);
    return () => disconnectBatchEvents();
  }, [token]);

  /* --- First-run Setup: hỏi API xem có cần cài đặt ban đầu không ------------
   * Chỉ chạy khi CHƯA đăng nhập; API cũ không có endpoint setup → catch rỗng
   * và rơi về LoginGate như trước (tương thích ngược). */
  const [setupStatus, setSetupStatus] = useState<SetupStatus | null>(null);
  const [setupChecked, setSetupChecked] = useState(false);
  useEffect(() => {
    if (auth) return;
    let cancelled = false;
    fetchSetupStatus()
      .then((s) => {
        if (!cancelled) setSetupStatus(s);
      })
      .catch(() => undefined)
      .finally(() => {
        if (!cancelled) setSetupChecked(true);
      });
    return () => {
      cancelled = true;
    };
  }, [auth]);

  if (!auth) {
    if (!setupChecked) {
      return (
        <div className="min-h-screen grid place-items-center bg-gradient-to-br from-teal-50/60 via-white to-stone-100">
          <Loader2 className="h-6 w-6 animate-spin text-stone-400" />
        </div>
      );
    }
    if (setupStatus?.setupRequired) {
      return <SetupGate status={setupStatus} />;
    }
    return <LoginGate onLogin={() => undefined} />;
  }

  const isAdmin = auth.role === "ADMIN";
  const visibleTabs = NAV_TABS.filter((tab) => !tab.dbaOnly || canSeeDbaConsole(auth.role));

  return (
    <div className="flex min-h-screen flex-col bg-[#fafaf9]">
      {/* Top bar */}
      <header className="sticky top-0 z-20 border-b border-stone-200/70 bg-white/90 backdrop-blur">
        <div className="mx-auto flex w-full max-w-[1600px] items-center justify-between gap-3 px-4 py-2.5 md:px-8">
          <div className="flex items-center gap-4">
            <div className="flex items-center gap-2.5">
              <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-sky-600 text-white">
                <Workflow className="h-4 w-4" />
              </div>
              <div className="leading-tight">
                <p className="text-sm font-semibold text-stone-800">DevHub Batch</p>
                <p className="text-[11px] text-muted-foreground">Ops Console</p>
              </div>
            </div>
            <nav className="flex items-center gap-1 overflow-x-auto">
              {visibleTabs.map((tab) => (
                <Link
                  key={tab.key}
                  href={tab.href}
                  className={cn(
                    "rounded-lg px-3 py-1.5 text-xs font-medium transition",
                    active === tab.key
                      ? "bg-sky-50 text-sky-700"
                      : "text-stone-500 hover:bg-stone-100 hover:text-stone-700",
                  )}
                >
                  {tab.label}
                </Link>
              ))}
            </nav>
          </div>
          <div className="flex items-center gap-2.5">
            <LanguageToggle />
            <div className="hidden items-center gap-2 sm:flex">
              <div className="flex h-7 w-7 items-center justify-center rounded-full bg-sky-600 text-[10px] font-semibold text-white">
                {auth.username.slice(0, 2).toUpperCase()}
              </div>
              <Badge
                variant="outline"
                className={cn(
                  "text-[10px]",
                  isAdmin
                    ? "border-sky-200 bg-sky-50 text-sky-700"
                    : auth.role === "DBA"
                      ? "border-amber-200 bg-amber-50 text-amber-700"
                      : "border-stone-300 bg-stone-100 text-stone-600",
                )}
              >
                {auth.role}
              </Badge>
            </div>
            <ChangePasswordDialog username={auth.username} />
            <Button
              variant="ghost"
              size="sm"
              className="h-8 rounded-lg text-muted-foreground hover:text-red-600"
              onClick={() => {
                clearAuth();
                disconnectBatchEvents();
              }}
            >
              <LogOut className="mr-1.5 h-3.5 w-3.5" /> Thoát
            </Button>
          </div>
        </div>
      </header>

      {children({ auth, socketStatus })}
    </div>
  );
}
