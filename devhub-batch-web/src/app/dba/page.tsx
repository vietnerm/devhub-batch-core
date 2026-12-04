"use client";

import ConsoleChrome from "@/components/batch/console-chrome";
import { DBAPanel } from "@/components/batch/dba-panel";

/**
 * Trang "DBA" (page /dba): diagnostics cơ sở dữ liệu cho vai trò ADMIN/DBA —
 * thông tin DB + Hikari pool, kiểm tra schema. Chỉ đọc; backend tự kiểm tra
 * quyền từng endpoint, VIEWER mở trang sẽ thấy thông báo không đủ quyền.
 */
export default function DbaPage() {
  return (
    <ConsoleChrome active="dba">
      {({ auth }) => <DBAPanel role={auth.role} />}
    </ConsoleChrome>
  );
}
