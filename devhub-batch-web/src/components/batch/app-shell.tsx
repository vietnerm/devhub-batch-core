"use client";

import { useEffect, useState, useSyncExternalStore } from "react";
import { LogOut, Workflow } from "lucide-react";
import { clearAuth, subscribeAuth, authSnapshot } from "@/lib/batch-api";
import {
  connectBatchEvents,
  disconnectBatchEvents,
  onSocketStatus,
  type SocketStatus,
} from "@/lib/batch-events";
import { cn } from "@/lib/utils";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { LoginGate } from "./login-gate";
import { OpsConsole } from "./ops-console";

/**
 * Single-view ops console (the "Job activity & operations" board).
 * Auth gate + WebSocket bridge live here; everything below is data panels.
 */
export default function AppShell() {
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

  if (!auth) {
    return <LoginGate onLogin={() => undefined} />;
  }

  const isAdmin = auth.role === "ADMIN";

  return (
    <div className="flex min-h-screen flex-col bg-[#fafaf9]">
      {/* Top bar */}
      <header className="sticky top-0 z-20 border-b border-stone-200/70 bg-white/90 backdrop-blur">
        <div className="mx-auto flex w-full max-w-[1600px] items-center justify-between gap-3 px-4 py-2.5 md:px-8">
          <div className="flex items-center gap-2.5">
            <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-sky-600 text-white">
              <Workflow className="h-4 w-4" />
            </div>
            <div className="leading-tight">
              <p className="text-sm font-semibold text-stone-800">DevHub Batch</p>
              <p className="text-[11px] text-muted-foreground">Ops Console</p>
            </div>
          </div>
          <div className="flex items-center gap-2.5">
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
                    : "border-stone-300 bg-stone-100 text-stone-600",
                )}
              >
                {auth.role}
              </Badge>
            </div>
            <Button
              variant="ghost"
              size="sm"
              className="h-8 rounded-lg text-muted-foreground hover:text-red-600"
              onClick={() => {
                clearAuth();
                disconnectBatchEvents();
              }}
            >
              <LogOut className="mr-1.5 h-3.5 w-3.5" />
              Thoát
            </Button>
          </div>
        </div>
      </header>

      <main className="flex-1">
        <OpsConsole isAdmin={isAdmin} socketStatus={socketStatus} />
      </main>
    </div>
  );
}
