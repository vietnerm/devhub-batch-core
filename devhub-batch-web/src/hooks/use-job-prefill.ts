"use client";

import { useCallback, useEffect, useState } from "react";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { toast } from "sonner";
import { api } from "@/lib/batch-api";
import type { JobCatalogResponse } from "@/lib/batch-types";
import { jobDefaultsJson, jobFunctionCodeSuggestion } from "@/lib/job-catalog-utils";
import type { TaskFormPrefill } from "@/components/batch/task-form-dialog";

/**
 * "Lên lịch cho job này" từ trang Danh mục Job — CTA ở /jobs dùng <Link>
 * điều hướng client-side về `/?job=<FQN>`.
 *
 * Bản cũ chụp `window.location.search` MỘT LẦN trong useState initializer
 * nên điều hướng client-side cập nhật URL mà luồng prefill không chạy lại:
 * form chỉ bật khi tải trực tiếp hoặc khi component remount (đăng xuất/
 * đăng nhập). Bản này đọc query REACTIVE qua `useSearchParams` — mọi thay
 * đổi URL đều được tiêu thụ, đúng một lần mỗi lần query xuất hiện:
 *
 *  1. Chỉ tiêu thụ khi quyền ADMIN đã sẵn sàng — đăng nhập SAU khi mở link
 *     (isAdmin false → true) vẫn xử lý được yêu cầu đã chờ trong URL.
 *  2. Fetch `/api/jobs/catalog` xong mới mở form với prefill đầy đủ
 *     (beanClass, functionCode/name gợi ý, tham số mặc định khai báo).
 *  3. Dọn `?job=` khỏi URL NGAY SAU khi đã xử lý xong bằng
 *     `router.replace(pathname)` (navigation chỉ đổi search-param trên cùng
 *     pathname — không tạo entry lịch sử, không remount): F5 sau đó không
 *     mở lại form; bấm lại CTA cho cùng job thì query được set lần nữa nên
 *     form vẫn mở như mong đợi. KHÔNG dọn trước khi fetch — deps đổi
 *     (jobParam → null) sẽ huỷ đúng promise đang chờ kết quả prefill.
 *  4. FQN không có trong danh mục → toast lỗi rõ ràng kèm gợi ý "Quét lại"
 *     thay vì âm thầm bỏ qua; API lỗi cũng báo thay vì nuốt im lặng.
 */
export function useJobPrefill(isAdmin: boolean): {
  prefill: TaskFormPrefill | null;
  dismissPrefill: () => void;
} {
  const router = useRouter();
  const pathname = usePathname();
  const searchParams = useSearchParams();
  const jobParam = searchParams.get("job");
  const [prefill, setPrefill] = useState<TaskFormPrefill | null>(null);

  useEffect(() => {
    if (!isAdmin || !jobParam) return;
    const fqn = jobParam;

    // Resolve metadata trong async callback (đúng pattern useBatchPolling —
    // không setState đồng bộ trong effect body).
    let cancelled = false;
    const clearQuery = () => router.replace(pathname, { scroll: false });
    void api<JobCatalogResponse>("/api/jobs/catalog")
      .then((res) => {
        if (cancelled) return;
        const job = res.items.find((j) => j.className === fqn);
        if (job) {
          setPrefill({
            beanClass: job.className,
            functionCode: jobFunctionCodeSuggestion(job),
            functionName: job.name !== job.simpleName ? job.name : "",
            parameters: jobDefaultsJson(job),
          });
          toast.info(`Đang lên lịch cho job ${job.simpleName}`, {
            description: "Form đã prefill beanClass + tham số mặc định — kiểm tra rồi bấm Tạo job.",
          });
        } else {
          toast.error(`Không tìm thấy job ${fqn} trong danh mục`, {
            description:
              "FQN không khớp job nào đang đăng ký trên classpath — kiểm tra lại link hoặc bấm “Quét lại” ở trang Danh mục Job rồi thử lần nữa.",
            duration: 10000,
          });
        }
        clearQuery();
      })
      .catch(() => {
        if (cancelled) return;
        toast.error("Không tải được danh mục job để prefill form", {
          description: `Yêu cầu lên lịch cho ${fqn} chưa xử lý được — thử lại từ trang Danh mục Job.`,
        });
        clearQuery();
      });
    return () => {
      cancelled = true;
    };
  }, [isAdmin, jobParam, pathname, router]);

  const dismissPrefill = useCallback(() => setPrefill(null), []);

  return { prefill, dismissPrefill };
}
