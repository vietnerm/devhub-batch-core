"use client";

import ConsoleChrome from "./console-chrome";
import { OpsConsole } from "./ops-console";

/**
 * The "Job activity & operations" board (page "/").
 * Auth gate + WebSocket bridge live in ConsoleChrome (shared with the
 * "Danh mục Job" page at /jobs); everything below is data panels.
 */
export default function AppShell() {
  return (
    <ConsoleChrome active="board">
      {({ auth, socketStatus }) => (
        <OpsConsole isAdmin={auth.role === "ADMIN"} socketStatus={socketStatus} />
      )}
    </ConsoleChrome>
  );
}
