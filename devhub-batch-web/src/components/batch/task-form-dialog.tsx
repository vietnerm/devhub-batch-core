"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { AlertTriangle, CheckCircle2, Loader2, Lock, Pause, Save, Sparkles } from "lucide-react";
import { cn } from "@/lib/utils";
import { api } from "@/lib/batch-api";
import type { CronCheckResponse, JobCatalogResponse, JobDescriptor, TaskDto } from "@/lib/batch-types";
import { jobDefaultsJson, jobFunctionCodeSuggestion } from "@/lib/job-catalog-utils";
import { statusToken } from "@/lib/status-token";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Textarea } from "@/components/ui/textarea";
import { toast } from "sonner";
import { ParamsEditor } from "./params-editor";

const TIMEZONES = ["Asia/Ho_Chi_Minh", "UTC", "Asia/Bangkok", "Asia/Singapore", "Europe/Berlin"];

/**
 * Prefill từ link "Lên lịch cho job này" (Danh mục Job → /?job=<FQN>):
 * beanClass bắt buộc, functionCode/functionName/parameters là gợi ý
 * sinh từ @BatchJob/@BatchParam của job.
 */
export type TaskFormPrefill = {
  beanClass: string;
  functionCode?: string;
  functionName?: string;
  parameters?: string | null;
};

interface FormState {
  taskName: string;
  functionCode: string;
  functionName: string;
  beanClass: string;
  scheduleType: "RECURRING" | "ONCE";
  cronExpression: string;
  scheduledTime: string;
  timezone: string;
  misfirePolicy: "FIRE_NOW" | "SKIP_TO_NEXT";
  priority: string;
  timeoutSeconds: string;
  requeueOnFailure: boolean;
  description: string;
  parameters: string | null;
}

function formFromTask(task: TaskDto): FormState {
  return {
    taskName: task.taskName,
    functionCode: task.functionCode ?? "",
    functionName: task.functionName ?? "",
    beanClass: task.beanClass,
    scheduleType: (task.scheduleType === "ONCE" ? "ONCE" : "RECURRING"),
    cronExpression: task.cronExpression ?? "0 0 3 * * *",
    scheduledTime: task.scheduledTime ? task.scheduledTime.slice(0, 16) : "",
    timezone: task.timezone ?? "Asia/Ho_Chi_Minh",
    misfirePolicy: (task.misfirePolicy === "SKIP_TO_NEXT" ? "SKIP_TO_NEXT" : "FIRE_NOW"),
    priority: String(task.priority ?? 0),
    timeoutSeconds: String(task.timeoutSeconds ?? 3600),
    requeueOnFailure: task.requeueOnFailure,
    description: task.description ?? "",
    parameters: task.parameters,
  };
}

const EMPTY_FORM: FormState = {
  taskName: "",
  functionCode: "",
  functionName: "",
  beanClass: "",
  scheduleType: "RECURRING",
  cronExpression: "0 0 3 * * *",
  scheduledTime: "",
  timezone: "Asia/Ho_Chi_Minh",
  misfirePolicy: "FIRE_NOW",
  priority: "0",
  timeoutSeconds: "3600",
  requeueOnFailure: false,
  description: "",
  parameters: null,
};

function formFromPrefill(prefill: TaskFormPrefill): FormState {
  return {
    ...EMPTY_FORM,
    beanClass: prefill.beanClass,
    functionCode: prefill.functionCode ?? "",
    functionName: prefill.functionName ?? "",
    parameters: prefill.parameters ?? null,
  };
}

export type TaskFormDialogProps = {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  /** When null → create mode. */
  task: TaskDto | null;
  /** Catalog prefill (create mode only) — beanClass + suggested code/params. */
  prefill?: TaskFormPrefill | null;
  /** Refresh boards/detail after pause/save. */
  onSaved: (resumed: boolean) => void;
  /** ADMIN flag — dialog is only reachable for admins anyway. */
  isAdmin: boolean;
  /** Pause from the "pause before edit" guide without closing the form. */
  onPauseTask: (task: TaskDto) => Promise<void>;
};

/**
 * Shared Create/Edit form (the old NewTaskDialog, extended):
 *
 *  - SCHEDULED → edit is locked with a "Tạm dừng trước khi sửa" guide (inline
 *    pause action); RUNNING → fully locked; PAUSED / ERROR / TIMEOUT / DEAD →
 *    editable and the row KEEPS its status after save (no auto-resume);
 *  - "Lưu & tiếp tục lịch" resumes the paused task explicitly after a
 *    confirmation dialog;
 *  - cron/timezone changes re-run the checker and preview the next 5 runs;
 *  - closing with unsaved changes asks before dropping them.
 */
export function TaskFormDialog(props: TaskFormDialogProps) {
  const { open, task } = props;
  // Remount when the dialog (re)opens so the form re-reads the task snapshot.
  // Deliberately NOT keyed by updatedAt: a background refresh while the user
  // is typing must never wipe their unsaved changes — only the status banner
  // follows the live task.
  return (
    <TaskFormDialogContent
      key={open ? `open-${task?.id ?? "new"}` : "closed"}
      {...props}
    />
  );
}

function TaskFormDialogContent({ open, onOpenChange, task, prefill, onSaved, isAdmin, onPauseTask }: TaskFormDialogProps) {
  const isEdit = task !== null;
  const initialForm = () => (task ? formFromTask(task) : prefill ? formFromPrefill(prefill) : EMPTY_FORM);
  const [form, setForm] = useState<FormState>(initialForm);
  const [initial] = useState<string>(() => JSON.stringify(initialForm()));
  const [check, setCheck] = useState<CronCheckResponse | null>(null);
  const [checking, setChecking] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [confirmResume, setConfirmResume] = useState(false);
  const [confirmDrop, setConfirmDrop] = useState(false);
  const [paramsError, setParamsError] = useState<string | null>(null);
  const [catalogJobs, setCatalogJobs] = useState<JobDescriptor[] | null>(null);
  const forceCloseRef = useRef(false);

  // Danh sách job đã đăng ký (chế độ tạo): chọn thay vì gõ tay FQN.
  useEffect(() => {
    if (!open) return;
    let cancelled = false;
    void api<JobCatalogResponse>("/api/jobs/catalog")
      .then((res) => {
        if (!cancelled) setCatalogJobs(res.items);
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [open]);

  const status = task?.status ?? "SCHEDULED";
  const token = statusToken(status);
  const pausedEdit = isEdit && status === "PAUSED";
  const scheduledEdit = isEdit && status === "SCHEDULED";
  const runningEdit = isEdit && status === "RUNNING";
  const errorLikeEdit = isEdit && ["ERROR", "TIMEOUT", "DEAD", "STOPPED"].includes(status);
  const formLocked = runningEdit || (isEdit && !isAdmin) || scheduledEdit;
  const dirty = JSON.stringify(form) !== initial;
  const saving = submitting;

  function update<K extends keyof FormState>(key: K, value: FormState[K]) {
    setForm((prev) => ({ ...prev, [key]: value }));
  }

  /** Chọn 1 job từ catalog: prefill beanClass + code/name gợi ý + tham số mặc định. */
  function applyCatalogJob(job: JobDescriptor) {
    setForm((prev) => ({
      ...prev,
      beanClass: job.className,
      functionCode: jobFunctionCodeSuggestion(job) || prev.functionCode,
      functionName: job.name !== job.simpleName ? job.name : prev.functionName,
      parameters: jobDefaultsJson(job) ?? prev.parameters,
    }));
  }

  const runCheck = useCallback(async () => {
    if (form.scheduleType === "RECURRING" && !form.cronExpression.trim()) {
      setCheck(null);
      return;
    }
    setChecking(true);
    try {
      const response = await api<CronCheckResponse>("/api/cron/check", {
        method: "POST",
        body: JSON.stringify({
          scheduleType: form.scheduleType,
          cronExpression: form.scheduleType === "RECURRING" ? form.cronExpression : null,
          timezone: form.timezone,
          scheduledTime:
            form.scheduleType === "ONCE" && form.scheduledTime ? `${form.scheduledTime}:00` : null,
        }),
      });
      setCheck(response);
    } catch {
      setCheck(null);
    } finally {
      setChecking(false);
    }
  }, [form.scheduleType, form.cronExpression, form.timezone, form.scheduledTime]);

  // Debounced auto-preview when the schedule definition changes.
  useEffect(() => {
    const timer = setTimeout(() => void runCheck(), 500);
    return () => clearTimeout(timer);
  }, [runCheck]);

  function requestClose(next: boolean) {
    if (!next && dirty && !forceCloseRef.current) {
      setConfirmDrop(true);
      return;
    }
    if (!next) {
      forceCloseRef.current = false;
    }
    onOpenChange(next);
  }

  async function submit(resumeAfterSave: boolean) {
    if (!form.taskName.trim() || !form.beanClass.trim()) {
      toast.error("taskName và BEAN_CLASS là bắt buộc");
      return;
    }
    if (paramsError) {
      toast.error("Parameters chưa hợp lệ — sửa lỗi trước khi lưu");
      return;
    }
    setSubmitting(true);
    try {
      const body = {
        taskName: form.taskName.trim(),
        functionCode: form.functionCode.trim() || null,
        functionName: form.functionName.trim() || null,
        beanClass: form.beanClass.trim(),
        scheduleType: form.scheduleType,
        cronExpression: form.scheduleType === "RECURRING" ? form.cronExpression.trim() : null,
        scheduledTime: form.scheduleType === "ONCE" && form.scheduledTime ? `${form.scheduledTime}:00` : null,
        timezone: form.timezone,
        misfirePolicy: form.misfirePolicy,
        priority: Number(form.priority) || 0,
        timeoutSeconds: Number(form.timeoutSeconds) || 3600,
        requeueOnFailure: form.requeueOnFailure,
        description: form.description.trim() || null,
        parameters: form.parameters,
        resumeAfterSave,
      };
      if (isEdit && task) {
        await api(`/api/tasks/${task.id}`, { method: "PUT", body: JSON.stringify(body) });
        toast.success(resumeAfterSave ? "Đã lưu và tiếp tục lịch chạy" : "Đã lưu thay đổi (task vẫn tạm dừng)");
      } else {
        await api("/api/tasks", { method: "POST", body: JSON.stringify(body) });
        toast.success("Đã tạo job mới");
      }
      forceCloseRef.current = true;
      onOpenChange(false);
      onSaved(resumeAfterSave);
    } catch (e) {
      toast.error(e instanceof Error ? e.message : "Lưu thay đổi thất bại");
    } finally {
      setSubmitting(false);
    }
  }

  const statusBanner = useMemo(() => {
    if (runningEdit) {
      return {
        tone: "border-amber-200 bg-amber-50 text-amber-800",
        icon: <Lock className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />,
        text: "Task đang chạy — form bị khóa. Đợi lần chạy kết thúc (hoặc timeout) rồi mới tạm dừng/sửa được.",
      };
    }
    if (scheduledEdit) {
      return {
        tone: "border-blue-200 bg-blue-50 text-blue-800",
        icon: <Pause className="mt-0.5 h-4 w-4 shrink-0 text-blue-600" />,
        text: "Task đang Đã lên lịch — phải Tạm dừng trước khi sửa để tránh thay đổi âm thầm lịch đang chạy. Lưu sau khi sửa sẽ giữ trạng thái tạm dừng.",
      };
    }
    if (pausedEdit) {
      return {
        tone: "border-stone-200 bg-stone-100 text-stone-700",
        icon: <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0 text-stone-500" />,
        text: "Task đang Tạm dừng — bạn có thể sửa. Sau khi Lưu task vẫn giữ trạng thái tạm dừng; dùng “Lưu & tiếp tục lịch” để chạy lại theo lịch mới.",
      };
    }
    if (errorLikeEdit) {
      return {
        tone: "border-red-200 bg-red-50 text-red-800",
        icon: <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />,
        text: `Task đang ở trạng thái ${token.label} (${token.technical}) — sửa được cấu hình; lịch mới có hiệu lực sau khi task được xử lý/resume.`,
      };
    }
    return null;
  }, [runningEdit, scheduledEdit, pausedEdit, errorLikeEdit, token]);

  return (
    <Dialog open={open} onOpenChange={requestClose}>
      <DialogContent
        className="max-h-[92vh] overflow-y-auto rounded-2xl sm:max-w-xl"
        onInteractOutside={(e) => {
          if (dirty) e.preventDefault();
        }}
      >
        <DialogHeader>
          <DialogTitle>{isEdit ? `Sửa task — ${task?.taskName}` : "Tạo job mới"}</DialogTitle>
          <DialogDescription>
            Task được lưu qua core repository — cron 6 fields (giây phút giờ ngày tháng thứ),
            NEXT_RUN_AT được tính lại tự động theo timezone khi lịch đổi.
          </DialogDescription>
        </DialogHeader>

        {statusBanner && (
          <div className={cn("flex items-start gap-2 rounded-xl border px-3 py-2.5", statusBanner.tone)}>
            {statusBanner.icon}
            <p className="text-xs leading-relaxed">{statusBanner.text}</p>
            {scheduledEdit && (
              <Button
                type="button"
                size="sm"
                variant="outline"
                className="ml-auto h-7 shrink-0 rounded-lg text-[11px]"
                disabled={!isAdmin || saving}
                onClick={() => task && void onPauseTask(task)}
              >
                <Pause className="mr-1 h-3 w-3" /> Tạm dừng ngay
              </Button>
            )}
          </div>
        )}

        <form
          onSubmit={(e) => {
            e.preventDefault();
            if (!formLocked) void submit(false);
          }}
          className="space-y-4"
        >
          <fieldset disabled={formLocked || saving} className="space-y-4 disabled:opacity-60">
            <div className="grid gap-4 sm:grid-cols-2">
              <div className="space-y-1.5">
                <Label htmlFor="taskName">Tên task (TASK_NAME) *</Label>
                <Input
                  id="taskName"
                  value={form.taskName}
                  onChange={(e) => update("taskName", e.target.value)}
                  placeholder="DEMO_MY_NEW_TASK"
                  className="font-mono"
                  required
                />
              </div>
              <div className="space-y-1.5">
                <Label htmlFor="functionCode">Function code</Label>
                <Input
                  id="functionCode"
                  value={form.functionCode}
                  onChange={(e) => update("functionCode", e.target.value)}
                  placeholder="DMO20"
                  className="font-mono"
                />
              </div>
            </div>

            <div className="space-y-1.5">
              <Label htmlFor="functionName">Tên hiển thị (Function name)</Label>
              <Input
                id="functionName"
                value={form.functionName}
                onChange={(e) => update("functionName", e.target.value)}
                placeholder="Báo cáo doanh thu hằng ngày"
              />
            </div>

            <div className="space-y-1.5">
              <Label htmlFor="beanClass">BEAN_CLASS (Runner class) *</Label>
              <Input
                id="beanClass"
                value={form.beanClass}
                onChange={(e) => update("beanClass", e.target.value)}
                placeholder="com.devhub.batch.api.demo.DemoHelloJob"
                className="font-mono text-xs"
              />
              {!isEdit && catalogJobs && catalogJobs.length > 0 && (
                <div className="max-h-28 space-y-0.5 overflow-y-auto rounded-lg border border-stone-200 bg-stone-50/60 p-1.5">
                  {catalogJobs.map((job) => (
                    <button
                      key={job.className}
                      type="button"
                      onClick={() => applyCatalogJob(job)}
                      title={`${job.className}${job.description ? " — " + job.description : ""}`}
                      className={cn(
                        "flex w-full items-center gap-2 rounded-md px-1.5 py-1 text-left transition hover:bg-white",
                        form.beanClass === job.className && "bg-white ring-1 ring-sky-300",
                      )}
                    >
                      <span className="shrink-0 font-mono text-[11px] text-stone-700">{job.simpleName}</span>
                      <span className="truncate text-[10px] text-muted-foreground">
                        {job.branch.site} / {job.branch.system} / {job.branch.function}
                      </span>
                      {job.paramsDeclared && (
                        <span className="ml-auto shrink-0 text-[10px] text-sky-600">{job.params.length} tham số</span>
                      )}
                    </button>
                  ))}
                </div>
              )}
            </div>

            <div className="grid gap-4 sm:grid-cols-2">
              <div className="space-y-1.5">
                <Label>Loại lịch (Schedule type)</Label>
                <Select
                  value={form.scheduleType}
                  onValueChange={(v) => update("scheduleType", v as FormState["scheduleType"])}
                >
                  <SelectTrigger className="w-full">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem value="RECURRING">RECURRING (cron lặp lại)</SelectItem>
                    <SelectItem value="ONCE">ONCE (chạy một lần)</SelectItem>
                  </SelectContent>
                </Select>
              </div>
              <div className="space-y-1.5">
                <Label>Timezone</Label>
                <Select value={form.timezone} onValueChange={(v) => update("timezone", v)}>
                  <SelectTrigger className="w-full">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    {TIMEZONES.map((tz) => (
                      <SelectItem key={tz} value={tz} className="font-mono text-xs">
                        {tz}
                      </SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </div>
            </div>

            {form.scheduleType === "RECURRING" ? (
              <div className="space-y-1.5">
                <Label htmlFor="cron">Cron 6 fields (giây phút giờ ngày tháng thứ) *</Label>
                <div className="flex gap-2">
                  <Input
                    id="cron"
                    value={form.cronExpression}
                    onChange={(e) => update("cronExpression", e.target.value)}
                    placeholder="0 0 3 * * *"
                    className="font-mono"
                  />
                  <Button
                    type="button"
                    variant="outline"
                    className="shrink-0 rounded-xl"
                    onClick={() => void runCheck()}
                    disabled={checking}
                  >
                    {checking ? (
                      <Loader2 className="mr-2 h-4 w-4 animate-spin" />
                    ) : (
                      <Sparkles className="mr-2 h-4 w-4" />
                    )}
                    Kiểm tra
                  </Button>
                </div>
              </div>
            ) : (
              <div className="space-y-1.5">
                <Label htmlFor="scheduledTime">Thời gian chạy một lần *</Label>
                <Input
                  id="scheduledTime"
                  type="datetime-local"
                  value={form.scheduledTime}
                  onChange={(e) => update("scheduledTime", e.target.value)}
                />
              </div>
            )}

            {check && (
              <div
                className={cn(
                  "rounded-xl border px-3 py-2.5 text-sm",
                  check.valid
                    ? "border-teal-200 bg-teal-50/70"
                    : "border-red-200 bg-red-50",
                )}
              >
                {check.valid ? (
                  <>
                    <p className="font-medium text-teal-800">
                      Lịch chạy hợp lệ ({check.scheduleType}) — 5 lần chạy kế tiếp theo {form.timezone}:
                    </p>
                    {check.nextRuns.length > 0 && (
                      <ul className="mt-1 space-y-0.5 font-mono text-xs text-teal-700">
                        {check.nextRuns.map((run) => (
                          <li key={run}>→ {run}</li>
                        ))}
                      </ul>
                    )}
                  </>
                ) : (
                  <p className="text-red-700">{check.message || "Lịch chạy không hợp lệ"}</p>
                )}
              </div>
            )}

            <div className="grid gap-4 sm:grid-cols-3">
              <div className="space-y-1.5">
                <Label htmlFor="misfire">Misfire policy</Label>
                <Select
                  value={form.misfirePolicy}
                  onValueChange={(v) => update("misfirePolicy", v as FormState["misfirePolicy"])}
                >
                  <SelectTrigger className="w-full">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem value="FIRE_NOW">FIRE_NOW</SelectItem>
                    <SelectItem value="SKIP_TO_NEXT">SKIP_TO_NEXT</SelectItem>
                  </SelectContent>
                </Select>
              </div>
              <div className="space-y-1.5">
                <Label htmlFor="priority">Priority</Label>
                <Input
                  id="priority"
                  type="number"
                  value={form.priority}
                  onChange={(e) => update("priority", e.target.value)}
                />
              </div>
              <div className="space-y-1.5">
                <Label htmlFor="timeout">Timeout (s)</Label>
                <Input
                  id="timeout"
                  type="number"
                  value={form.timeoutSeconds}
                  onChange={(e) => update("timeoutSeconds", e.target.value)}
                />
              </div>
            </div>

            <div className="flex items-center justify-between rounded-xl border border-stone-200 px-4 py-3">
              <div>
                <p className="text-sm font-medium">Requeue khi lỗi</p>
                <p className="text-xs text-muted-foreground">
                  Tự động đặt lại lịch chạy nếu lần chạy FAILED
                </p>
              </div>
              <Switch
                checked={form.requeueOnFailure}
                onCheckedChange={(v) => update("requeueOnFailure", v)}
              />
            </div>

            <div className="space-y-1.5">
              <Label htmlFor="description">Mô tả (Description)</Label>
              <Textarea
                id="description"
                value={form.description}
                onChange={(e) => update("description", e.target.value)}
                placeholder="Task chạy lúc 03:00 mỗi ngày theo giờ Việt Nam..."
                rows={2}
              />
            </div>

            <div className="space-y-1.5">
              <Label>Tham số mặc định (parameters)</Label>
              <p className="text-[11px] leading-relaxed text-muted-foreground">
                Dùng cho mọi lần chạy theo lịch; riêng lần bấm Chạy ngay có thể override từng key.
              </p>
              <ParamsEditor
                value={form.parameters}
                onChange={(json, err) => {
                  setForm((prev) => ({ ...prev, parameters: json }));
                  setParamsError(err);
                }}
              />
            </div>
          </fieldset>

          <div className="flex flex-wrap items-center justify-end gap-2 border-t border-stone-100 pt-3">
            <Button type="button" variant="outline" className="rounded-xl" onClick={() => requestClose(false)}>
              {dirty ? "Đóng (có thay đổi)" : "Đóng"}
            </Button>
            {isEdit && pausedEdit && (
              <Button
                type="button"
                variant="outline"
                className="rounded-xl border-emerald-200 text-emerald-700 hover:bg-emerald-50"
                disabled={formLocked || saving || Boolean(paramsError)}
                onClick={() => setConfirmResume(true)}
                title="Lưu thay đổi rồi resume task (hỏi xác nhận trước)"
              >
                <Save className="mr-2 h-4 w-4" /> Lưu &amp; tiếp tục lịch
              </Button>
            )}
            <Button
              type="button"
              className="rounded-xl"
              disabled={formLocked || saving || Boolean(paramsError)}
              onClick={() => void submit(false)}
            >
              {saving && <Loader2 className="mr-2 h-4 w-4 animate-spin" />}
              {isEdit ? "Lưu" : "Tạo job"}
            </Button>
          </div>
        </form>

        {/* Save & resume confirmation */}
        <AlertDialog open={confirmResume} onOpenChange={setConfirmResume}>
          <AlertDialogContent className="rounded-2xl">
            <AlertDialogHeader>
              <AlertDialogTitle>Lưu &amp; tiếp tục lịch chạy?</AlertDialogTitle>
              <AlertDialogDescription>
                Task sẽ được lưu thay đổi và chuyển ngay về <b>Đã lên lịch</b> — scheduler sẽ tính lại lần chạy
                kế tiếp theo lịch mới ({form.scheduleType === "RECURRING" ? form.cronExpression : form.scheduledTime} · {form.timezone}).
                Nếu không muốn chạy lại ngay, dùng nút “Lưu” (task giữ trạng thái tạm dừng).
              </AlertDialogDescription>
            </AlertDialogHeader>
            <AlertDialogFooter>
              <AlertDialogCancel className="rounded-xl">Vẫn chỉ lưu</AlertDialogCancel>
              <AlertDialogAction
                className="rounded-xl bg-emerald-600 hover:bg-emerald-700"
                onClick={() => {
                  setConfirmResume(false);
                  void submit(true);
                }}
              >
                Lưu &amp; tiếp tục lịch
              </AlertDialogAction>
            </AlertDialogFooter>
          </AlertDialogContent>
        </AlertDialog>

        {/* Unsaved changes guard */}
        <AlertDialog open={confirmDrop} onOpenChange={setConfirmDrop}>
          <AlertDialogContent className="rounded-2xl">
            <AlertDialogHeader>
              <AlertDialogTitle>Có thay đổi chưa lưu</AlertDialogTitle>
              <AlertDialogDescription>
                Đóng bây giờ sẽ bỏ toàn bộ thay đổi chưa lưu. Không có gì được ghi vào task.
              </AlertDialogDescription>
            </AlertDialogHeader>
            <AlertDialogFooter>
              <AlertDialogCancel className="rounded-xl">Tiếp tục sửa</AlertDialogCancel>
              <AlertDialogAction
                className="rounded-xl bg-red-600 hover:bg-red-700"
                onClick={() => {
                  setConfirmDrop(false);
                  forceCloseRef.current = true;
                  requestClose(false);
                }}
              >
                Bỏ thay đổi và đóng
              </AlertDialogAction>
            </AlertDialogFooter>
          </AlertDialogContent>
        </AlertDialog>
      </DialogContent>
    </Dialog>
  );
}
