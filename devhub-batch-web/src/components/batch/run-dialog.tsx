"use client";

import { useMemo, useState } from "react";
import { AlertTriangle, Loader2, Play, Zap } from "lucide-react";
import { api } from "@/lib/batch-api";
import { statusToken } from "@/lib/status-token";
import type { TaskDto, TriggerResponse } from "@/lib/batch-types";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { ParamsEditor, ParamsPreview, mergeParams } from "./params-editor";

type RunDialogProps = {
  task: TaskDto | null;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  /** Called after the API accepted the run request (REQUESTED + runId). */
  onAccepted: (response: TriggerResponse) => void;
};

/**
 * "Chạy ngay" confirmation: shows the task's default parameters, an optional
 * per-run override and the effective merged preview. The request only queues
 * a run (REQUESTED) — the scheduler/worker still has to pick it up; the
 * inspector's run tracker follows the runId from here.
 */
export function RunDialog({ task, open, onOpenChange, onAccepted }: RunDialogProps) {
  const [override, setOverride] = useState<string | null>(null);
  const [overrideError, setOverrideError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [apiError, setApiError] = useState<string | null>(null);

  const effective = useMemo(
    () => mergeParams(task?.parameters ?? null, override),
    [task, override],
  );
  const blocked = Boolean(overrideError) || Boolean(effective.error);

  function close(next: boolean) {
    if (!next) {
      // Reset transient state when dismissing the dialog.
      setOverride(null);
      setOverrideError(null);
      setApiError(null);
      setSubmitting(false);
    }
    onOpenChange(next);
  }

  async function submit() {
    if (!task) return;
    setSubmitting(true);
    setApiError(null);
    try {
      const response = await api<TriggerResponse>(`/api/tasks/${task.id}/trigger`, {
        method: "POST",
        body: JSON.stringify({ parameters: override }),
      });
      onAccepted(response);
      close(false);
    } catch (e) {
      setApiError(e instanceof Error ? e.message : "Không gửi được yêu cầu chạy");
      setSubmitting(false);
    }
  }

  if (!task) return null;
  const token = statusToken(task.status);
  return (
    <Dialog open={open} onOpenChange={close}>
      <DialogContent className="max-h-[92vh] overflow-y-auto rounded-2xl sm:max-w-lg">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <Zap className="h-4 w-4 text-blue-600" /> Chạy ngay — {task.taskName}
          </DialogTitle>
          <DialogDescription>
            Yêu cầu được tiếp nhận theo lô: API chỉ xác nhận <b>đã nhận yêu cầu</b>, scheduler mới gán worker chạy.
            Override chỉ áp dụng cho lần chạy này, không đổi cấu hình mặc định.
          </DialogDescription>
        </DialogHeader>

        <div className="space-y-4">
          {task.status !== "SCHEDULED" && (
            <div className="flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2.5">
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
              <p className="text-xs leading-relaxed text-amber-800">
                Task đang ở trạng thái <b>{token.label}</b> ({token.technical}) — chỉ task Đã lên lịch (SCHEDULED)
                mới gửi được yêu cầu chạy ngay.
              </p>
            </div>
          )}

          <div className="space-y-1.5">
            <p className="text-xs font-semibold text-stone-700">Tham số mặc định của task</p>
            <ParamsPreview json={task.parameters} />
          </div>

          <div className="space-y-1.5">
            <p className="text-xs font-semibold text-stone-700">Override cho lần chạy này (tuỳ chọn)</p>
            <ParamsEditor
              value={override}
              compact
              emptyHint="Không có override — lần chạy dùng đúng tham số mặc định."
              onChange={(json, err) => {
                setOverride(json);
                setOverrideError(err);
              }}
            />
          </div>

          <div className="space-y-1.5">
            <p className="text-xs font-semibold text-stone-700">
              Tham số hiệu lực (mặc định + override, đã che secret)
            </p>
            {effective.error ? (
              <p className="rounded-lg border border-red-200 bg-red-50 px-2.5 py-2 text-[11px] text-red-700">
                {effective.error}
              </p>
            ) : (
              <ParamsPreview json={effective.json} />
            )}
          </div>

          {apiError && (
            <div className="rounded-xl border border-red-200 bg-red-50 px-3 py-2.5">
              <p className="text-xs font-semibold text-red-700">Yêu cầu chưa được tiếp nhận</p>
              <p className="mt-1 text-[11px] leading-relaxed text-red-600">{apiError}</p>
            </div>
          )}

          <div className="flex items-center justify-between gap-2 border-t border-stone-100 pt-3">
            <p className="text-[11px] text-muted-foreground">
              Sau khi gửi: inspector hiển thị <b>Đã nhận yêu cầu → Đang chạy → Kết quả</b> theo runId.
            </p>
            <div className="flex shrink-0 gap-2">
              <Button type="button" variant="outline" className="rounded-xl" onClick={() => close(false)} disabled={submitting}>
                Hủy
              </Button>
              <Button
                type="button"
                className="rounded-xl bg-blue-600 hover:bg-blue-700"
                disabled={submitting || blocked || task.status !== "SCHEDULED"}
                onClick={submit}
              >
                {submitting ? (
                  <Loader2 className="mr-2 h-4 w-4 animate-spin" />
                ) : (
                  <Play className="mr-2 h-4 w-4" />
                )}
                Chạy ngay
              </Button>
            </div>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  );
}
