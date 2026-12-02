"use client";

import { useMemo, useState } from "react";
import { AlertTriangle, Loader2, Play, ShieldAlert, Zap } from "lucide-react";
import { ApiError, api } from "@/lib/batch-api";
import { statusToken } from "@/lib/status-token";
import { RUNNABLE_STATUSES, type TaskDto, type TriggerResponse } from "@/lib/batch-types";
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

const RUNNABLE = new Set<string>(RUNNABLE_STATUSES);

/** Per-state operator explanation: why the button is (dis)abled and what happens. */
function stateNotice(task: TaskDto): {
  tone: "warn" | "info" | "danger" | "neutral";
  oneShot: boolean;
  title: string;
  body: string;
} | null {
  const token = statusToken(task.status);
  if (task.lastTriggerId) {
    // Pending/active run request wins over the state notice: a second request
    // would be rejected with RUN_REQUEST_PENDING, so explain that upfront.
    return {
      tone: "warn",
      oneShot: true,
      title: "Đã có yêu cầu chạy đang chờ",
      body: `Yêu cầu trước đó (run ${task.lastTriggerId}) vẫn đang chờ scheduler/worker hoặc đang thực hiện. Yêu cầu mới sẽ không ghi đè yêu cầu cũ — đợi lần chạy đó kết thúc rồi gửi yêu cầu mới.`,
    };
  }
  if (task.status === "RUNNING") {
    return {
      tone: "info",
      oneShot: false,
      title: `Task ${token.label} (${task.status}) — không thể chạy trùng`,
      body: "Một worker đang thực thi task. Đợi lần chạy kết thúc (hoặc timeout) rồi mới gửi được yêu cầu mới — nút được khóa để tránh ghi đè lần chạy đang thực hiện.",
    };
  }
  if (task.status === "STOPPED") {
    return {
      tone: "neutral",
      oneShot: false,
      title: `Task ${token.label} (${task.status}) — trạng thái kết thúc`,
      body: "Task đã dừng hẳn, không nhận yêu cầu chạy. Nếu cần chạy lại: kiểm tra/sửa cấu hình rồi kích hoạt lại lịch (hoặc tạo task mới).",
    };
  }
  if (task.status === "COMPLETED") {
    return {
      tone: "neutral",
      oneShot: false,
      title: `Task ${token.label} (${task.status})`,
      body: "Lịch chạy một lần đã hoàn thành. Cần chạy lại thì sửa scheduledTime hoặc tạo task mới.",
    };
  }
  if (task.status === "PAUSED") {
    return {
      tone: "warn",
      oneShot: true,
      title: "Chạy thử MỘT lần cho task đang tạm dừng",
      body: "Lần chạy này KHÔNG tiếp tục lịch định kỳ: task quay lại Đã tạm dừng (PAUSED) khi chạy xong. Muốn lịch chạy lại hoạt động, dùng Tiếp tục (resume) một cách tường minh.",
    };
  }
  if (task.status === "ERROR" || task.status === "TIMEOUT" || task.status === "DEAD") {
    return {
      tone: "danger",
      oneShot: true,
      title: `Chạy thử MỘT lần cho task ${token.label} (${task.status})`,
      body: "Yêu cầu này chỉ kiểm tra xem task chạy được không: trạng thái lỗi và diagnostic được GIỮ NGUYÊN, lịch định kỳ không được bật lại. Nếu lần chạy thành công và bạn muốn quay lại lịch, dùng nút Kích hoạt lại sau đó.",
    };
  }
  return null;
}

/** Friendly, actionable message per backend error classification. */
function apiErrorLines(error: ApiError | null): { title: string; body: string } {
  if (!error) return { title: "", body: "" };
  switch (error.code) {
    case "RUN_REQUEST_PENDING":
      return { title: "Đã có yêu cầu chạy khác đang chờ", body: error.message };
    case "TASK_STATE_CONFLICT":
      return {
        title: "Task vừa đổi trạng thái",
        body: `${error.message} Hãy đóng hộp thoại, bấm Làm mới để lấy trạng thái mới nhất rồi thử lại — tham số bạn nhập vẫn được giữ.`,
      };
    case "DB_SCHEMA_MISMATCH":
      return {
        title: "Lỗi schema cơ sở dữ liệu",
        body: `${error.message} (mã ${error.code})`,
      };
    case "VALIDATION":
      return { title: "Tham số chưa hợp lệ", body: error.message };
    default:
      return {
        title: error.status >= 500 ? "Lỗi hệ thống khi ghi nhận yêu cầu" : "Yêu cầu chưa được tiếp nhận",
        body: error.code ? `${error.message} (mã ${error.code})` : error.message,
      };
  }
}

/**
 * Run-request dialog with two clearly separated semantics:
 *  - SCHEDULED  → "Chạy ngay": regular run-now, NEXT_RUN_AT pulled forward.
 *  - PAUSED / ERROR / TIMEOUT / DEAD → "Chạy thử một lần": one-shot test run,
 *    pre-run status restored afterwards, schedule untouched.
 * Blocked states (RUNNING / STOPPED / COMPLETED) keep the dialog open with a
 * concrete explanation and next action instead of a silently locked button.
 */
export function RunDialog({ task, open, onOpenChange, onAccepted }: RunDialogProps) {
  const [override, setOverride] = useState<string | null>(null);
  const [overrideError, setOverrideError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [apiError, setApiError] = useState<ApiError | null>(null);

  const effective = useMemo(
    () => mergeParams(task?.parameters ?? null, override),
    [task, override],
  );
  const blocked = Boolean(overrideError) || Boolean(effective.error);
  const notice = task ? stateNotice(task) : null;
  const runnable = task != null && RUNNABLE.has(task.status) && !task.lastTriggerId;
  const oneShot = notice?.oneShot ?? false;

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
      // Keep the dialog open with the entered parameters intact; classify the
      // failure (validation vs state change vs database) for the operator.
      setApiError(e instanceof ApiError ? e : new ApiError(0, e instanceof Error ? e.message : "Không gửi được yêu cầu chạy"));
      setSubmitting(false);
    }
  }

  if (!task) return null;
  const token = statusToken(task.status);
  const errorLines = apiErrorLines(apiError);
  return (
    <Dialog open={open} onOpenChange={close}>
      <DialogContent className="max-h-[92vh] overflow-y-auto rounded-2xl sm:max-w-lg">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            {oneShot ? (
              <ShieldAlert className="h-4 w-4 text-amber-600" />
            ) : (
              <Zap className="h-4 w-4 text-blue-600" />
            )}
            {oneShot ? "Chạy thử một lần — " : "Chạy ngay — "}
            {task.taskName}
          </DialogTitle>
          <DialogDescription>
            Yêu cầu được tiếp nhận theo lô: API chỉ xác nhận <b>đã nhận yêu cầu</b> (REQUESTED),
            scheduler mới gán worker chạy. Override chỉ áp dụng cho lần chạy này, không đổi cấu hình mặc định.
          </DialogDescription>
        </DialogHeader>

        <div className="space-y-4">
          {notice && (
            <div
              className={
                notice.tone === "danger"
                  ? "flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3 py-2.5"
                  : notice.tone === "warn"
                    ? "flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2.5"
                    : notice.tone === "info"
                      ? "flex items-start gap-2 rounded-xl border border-cyan-200 bg-cyan-50 px-3 py-2.5"
                      : "flex items-start gap-2 rounded-xl border border-stone-200 bg-stone-50 px-3 py-2.5"
              }
            >
              <AlertTriangle
                className={
                  "mt-0.5 h-4 w-4 shrink-0 " +
                  (notice.tone === "danger"
                    ? "text-red-600"
                    : notice.tone === "warn"
                      ? "text-amber-600"
                      : notice.tone === "info"
                        ? "text-cyan-600"
                        : "text-stone-500")
                }
              />
              <div>
                <p
                  className={
                    "text-xs font-semibold " +
                    (notice.tone === "danger"
                      ? "text-red-800"
                      : notice.tone === "warn"
                        ? "text-amber-800"
                        : notice.tone === "info"
                          ? "text-cyan-800"
                          : "text-stone-700")
                  }
                >
                  {notice.title}
                </p>
                <p
                  className={
                    "mt-1 text-xs leading-relaxed " +
                    (notice.tone === "danger"
                      ? "text-red-700"
                      : notice.tone === "warn"
                        ? "text-amber-800"
                        : notice.tone === "info"
                          ? "text-cyan-800"
                          : "text-stone-600")
                  }
                >
                  {notice.body}
                </p>
              </div>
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
              <p className="text-xs font-semibold text-red-700">{errorLines.title || "Yêu cầu chưa được tiếp nhận"}</p>
              <p className="mt-1 text-[11px] leading-relaxed text-red-600">{errorLines.body}</p>
            </div>
          )}

          <div className="flex items-center justify-between gap-2 border-t border-stone-100 pt-3">
            <p className="text-[11px] text-muted-foreground">
              Sau khi gửi: inspector hiển thị <b>Đã nhận yêu cầu → Đang chạy → Kết quả</b> theo runId
              {oneShot ? ", và task quay về trạng thái cũ khi chạy xong." : "."}
            </p>
            <div className="flex shrink-0 gap-2">
              <Button type="button" variant="outline" className="rounded-xl" onClick={() => close(false)} disabled={submitting}>
                Hủy
              </Button>
              <Button
                type="button"
                className={oneShot ? "rounded-xl bg-amber-600 hover:bg-amber-700" : "rounded-xl bg-blue-600 hover:bg-blue-700"}
                disabled={submitting || blocked || !runnable}
                title={
                  !runnable
                    ? task.status === "RUNNING"
                      ? "Task đang chạy — đợi lần chạy kết thúc"
                      : task.lastTriggerId
                        ? "Đã có yêu cầu chạy đang chờ (runId " + task.lastTriggerId + ")"
                        : "Trạng thái " + task.status + " không nhận yêu cầu chạy"
                    : oneShot
                      ? "Chạy thử MỘT lần — task quay về trạng thái " + task.status + " khi chạy xong"
                      : "Chạy ngay — scheduler sẽ gán worker"
                }
                onClick={submit}
              >
                {submitting ? (
                  <Loader2 className="mr-2 h-4 w-4 animate-spin" />
                ) : (
                  <Play className="mr-2 h-4 w-4" />
                )}
                {oneShot ? "Chạy thử một lần" : "Chạy ngay"}
              </Button>
            </div>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  );
}
