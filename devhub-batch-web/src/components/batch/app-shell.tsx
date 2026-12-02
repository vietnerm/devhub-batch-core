"use client";

import { Suspense } from "react";
import ConsoleChrome from "./console-chrome";
import { OpsConsole } from "./ops-console";

/**
 * The "Job activity & operations" board (page "/").
 * Auth gate + WebSocket bridge live in ConsoleChrome (shared with the
 * "Danh mục Job" page at /jobs); everything below is data panels.
 *
 * OpsConsole đọc `?job=<FQN>` qua useSearchParams (useJobPrefill) — route
 * "/" bị prerender tĩnh nên boundary này bắt buộc: phần dùng query được
 * client-side render, phần trên (auth gate) vẫn prerender bình thường.
 */
export default function AppShell() {
  return (
    <ConsoleChrome active="board">
      {({ auth, socketStatus }) => (
        <Suspense fallback={null}>
          <OpsConsole isAdmin={auth.role === "ADMIN"} socketStatus={socketStatus} />
        </Suspense>
      )}
    </ConsoleChrome>
  );
}
