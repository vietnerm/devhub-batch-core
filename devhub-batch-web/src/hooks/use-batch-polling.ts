"use client";

import { useCallback, useEffect, useRef, useState } from "react";

/**
 * Simple polling data hook (5s default) — the safety net behind the
 * WebSocket event stream. Keeps working even when WS is unavailable.
 */
export function useBatchPolling<T>(fetcher: () => Promise<T>, intervalMs = 5000) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<Error | null>(null);
  const [loading, setLoading] = useState(true);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const fetcherRef = useRef(fetcher);

  useEffect(() => {
    fetcherRef.current = fetcher;
  }, [fetcher]);

  const refresh = useCallback(async () => {
    try {
      const result = await fetcherRef.current();
      // setState inside the async fetch callback (external-system event),
      // never synchronously in an effect body — avoids cascading renders
      // and satisfies react-hooks/set-state-in-effect.
      setData(result);
      setUpdatedAt(new Date());
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e : new Error(String(e)));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refresh();
    const timer = setInterval(() => void refresh(), intervalMs);
    return () => clearInterval(timer);
  }, [refresh, intervalMs]);

  return { data, error, loading, updatedAt, refresh };
}
