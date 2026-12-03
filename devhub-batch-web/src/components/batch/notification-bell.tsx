"use client";

import { useState } from "react";
import { Bell, BellOff } from "lucide-react";
import { cn } from "@/lib/utils";
import { fmtRelative } from "@/lib/batch-format";
import { useI18n } from "@/lib/i18n";
import type { WatchlistAlert } from "@/hooks/use-watchlist";

/**
 * Notification bell (MVP in-app): badge số cảnh báo chưa đọc + dropdown liệt
 * kê cảnh báo derive từ watchlist (task lỗi, worker mất heartbeat, pin thiếu
 * entity). "Đọc hết" ghi localStorage — không có bảng alert phía backend.
 */

type T = ReturnType<typeof useI18n>["t"];

type NotificationBellProps = {
  alerts: WatchlistAlert[];
  unreadAlerts: WatchlistAlert[];
  onMarkRead: () => void;
  t: T;
};

export function NotificationBell({ alerts, unreadAlerts, onMarkRead, t }: NotificationBellProps) {
  const [open, setOpen] = useState(false);
  const unreadKeys = new Set(unreadAlerts.map((alert) => alert.key));
  const unreadCount = unreadAlerts.length;

  return (
    <div className="relative">
      <button
        type="button"
        aria-label={t("bell.title")}
        title={t("bell.title")}
        onClick={() => setOpen((prev) => !prev)}
        className={cn(
          "relative rounded-xl border border-stone-200 bg-white p-2 text-stone-500 transition hover:bg-stone-50 hover:text-stone-700",
          open && "bg-stone-50 text-stone-700",
        )}
      >
        {alerts.length === 0 ? <BellOff className="h-4 w-4" /> : <Bell className="h-4 w-4" />}
        {unreadCount > 0 && (
          <span
            data-testid="bell-unread"
            title={t("bell.unreadCount", { count: unreadCount })}
            className="absolute -right-1 -top-1 flex h-4 min-w-4 items-center justify-center rounded-full bg-red-600 px-1 text-[10px] font-bold text-white"
          >
            {unreadCount > 9 ? "9+" : unreadCount}
          </span>
        )}
      </button>

      {open && (
        <div className="absolute right-0 top-11 z-30 w-80 rounded-xl border border-stone-200 bg-white shadow-lg">
          <div className="flex items-center justify-between border-b border-stone-100 px-3 py-2">
            <p className="text-xs font-semibold text-stone-800">{t("bell.title")}</p>
            {unreadCount > 0 && (
              <button
                type="button"
                onClick={onMarkRead}
                className="rounded-md px-1.5 py-0.5 text-[11px] font-medium text-sky-700 transition hover:bg-sky-50"
              >
                {t("bell.markAllRead")}
              </button>
            )}
          </div>
          <div className="max-h-72 overflow-y-auto">
            {alerts.length === 0 ? (
              <p className="px-3 py-6 text-center text-xs text-muted-foreground">{t("bell.empty")}</p>
            ) : (
              alerts.map((alert) => {
                const read = !unreadKeys.has(alert.key);
                return (
                  <div
                    key={alert.key}
                    className={cn(
                      "flex items-start gap-2 border-b border-stone-50 px-3 py-2.5 last:border-none",
                      read ? "opacity-60" : "bg-red-50/40",
                    )}
                  >
                    <span
                      className={cn(
                        "mt-1 inline-block h-2 w-2 shrink-0 rounded-full",
                        read ? "bg-stone-300" : "bg-red-500",
                      )}
                    />
                    <div className="min-w-0">
                      <p className="text-xs font-semibold leading-snug text-stone-800">
                        {t(alert.titleKey, alert.titleVars)}
                      </p>
                      {alert.descKey && (
                        <p className="mt-0.5 text-[11px] leading-snug text-stone-500">
                          {t(alert.descKey, alert.descVars)}
                        </p>
                      )}
                      {alert.at && (
                        <p className="mt-0.5 text-[10px] text-stone-400">{fmtRelative(alert.at)}</p>
                      )}
                    </div>
                  </div>
                );
              })
            )}
          </div>
        </div>
      )}
    </div>
  );
}
