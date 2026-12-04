"use client";

import { useEffect, useState } from "react";
import { api } from "@/lib/batch-api";
import type { TaskHealth } from "@/lib/batch-types";

/**
 * Health breakdown cho task đang mở trong inspector — fetch khi đổi task
 * và khi console refresh (WS event / refreshTick). Polling không cần: panel
 * chỉ hiển thị aggregate; các log thực tế đã có polling riêng trong tab
 * lịch sử. Fetch defer qua macrotask (không setState đồng bộ trong effect
 * body — pattern react-hooks/set-state-in-effect).
 */
export function useTaskHealth(taskId: number | null, refreshTick: number) {
  const [data, setData] = useState<TaskHealth | null>(null);
  const [error, setError] = useState<Error | null>(null);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    let cancelled = false;
    const timer = setTimeout(() => {
      if (taskId === null) {
        setData(null);
        setError(null);
        setLoading(false);
        return;
      }
      setLoading(true);
      void api<TaskHealth>(`/api/tasks/${taskId}/health`)
        .then((health) => {
          if (!cancelled) {
            setData(health);
            setError(null);
          }
        })
        .catch((e: unknown) => {
          if (!cancelled) setError(e instanceof Error ? e : new Error(String(e)));
        })
        .finally(() => {
          if (!cancelled) setLoading(false);
        });
    }, 0);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [taskId, refreshTick]);

  return { data, error, loading };
}
