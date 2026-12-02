"use client";

import ConsoleChrome from "@/components/batch/console-chrome";
import { JobCatalog } from "@/components/batch/job-catalog";

/**
 * "Danh mục Job" (page /jobs): job registry quét từ classpath — mọi batch
 * java đã đăng ký, tham số khai báo, và link "Lên lịch cho job này" về board
 * (?job=<FQN>) để tạo schedule với form prefill.
 */
export default function JobsPage() {
  return (
    <ConsoleChrome active="catalog">
      {({ auth }) => <JobCatalog isAdmin={auth.role === "ADMIN"} />}
    </ConsoleChrome>
  );
}
