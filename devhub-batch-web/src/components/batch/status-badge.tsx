"use client";

import { Badge } from "@/components/ui/badge";
import { cn } from "@/lib/utils";
import { statusToken } from "@/lib/status-token";

/** Unified status badge (worker monitor, stats pills, toasts). */
export function StatusBadge({ status, className }: { status: string; className?: string }) {
  const token = statusToken(status);
  return (
    <Badge
      variant="outline"
      title={`${status} — ${token.label}`}
      className={cn("font-medium", token.chip, className)}
    >
      {token.pulse && (
        <span className="mr-1.5 inline-block h-1.5 w-1.5 rounded-full bg-current animate-pulse" />
      )}
      {token.label}
    </Badge>
  );
}
