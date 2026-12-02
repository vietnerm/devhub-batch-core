"use client";

import { useMemo, useState } from "react";
import { Braces, Plus, Trash2 } from "lucide-react";
import { cn } from "@/lib/utils";
import { Input } from "@/components/ui/input";
import { Button } from "@/components/ui/button";
import { Textarea } from "@/components/ui/textarea";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";

/**
 * Parameter editor for the task form and the per-run override dialog.
 *
 * Contract (mirrors backend TaskParams):
 *  - a JSON object of key → value; sensitive keys (password, token, api key...)
 *    are masked server-side before persistence — always reference a secret
 *    (e.g. "vault:db/main") instead of inlining the value;
 *  - two input modes: typed key/value rows (string | number | boolean | JSON)
 *    and a raw JSON textarea for technical users.
 */

export type ParamType = "string" | "number" | "boolean" | "json";

export interface ParamRow {
  key: string;
  type: ParamType;
  value: string; // raw input; interpreted per type
}

function rowsFromJson(json: string | null | undefined): ParamRow[] {
  if (!json) return [];
  let obj: Record<string, unknown>;
  try {
    const parsed = JSON.parse(json);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return [];
    obj = parsed as Record<string, unknown>;
  } catch {
    return [];
  }
  return Object.entries(obj).map(([key, value]) => {
    if (typeof value === "number") return { key, type: "number" as ParamType, value: String(value) };
    if (typeof value === "boolean") return { key, type: "boolean" as ParamType, value: String(value) };
    if (typeof value === "string") return { key, type: "string" as ParamType, value };
    return { key, type: "json" as ParamType, value: JSON.stringify(value) };
  });
}

function serialize(rows: ParamRow[]): { json: string | null; error: string | null } {
  if (rows.length === 0) return { json: null, error: null };
  const obj: Record<string, unknown> = {};
  for (const row of rows) {
    const key = row.key.trim();
    if (!key) return { json: null, error: "Có key rỗng — hãy đặt tên cho mọi tham số." };
    if (key.toLowerCase().match(/password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|private[_-]?key|credential|auth/)) {
      return {
        json: null,
        error: `"${key}" trông như thông tin nhạy cảm — hãy truyền tham chiếu secret (ví dụ "vault:db/main") thay vì giá trị thật.`,
      };
    }
    if (row.type === "number") {
      const num = Number(row.value);
      if (row.value.trim() === "" || Number.isNaN(num)) {
        return { json: null, error: `"${key}" phải là số hợp lệ.` };
      }
      obj[key] = num;
    } else if (row.type === "boolean") {
      obj[key] = row.value === "true";
    } else if (row.type === "json") {
      try {
        obj[key] = JSON.parse(row.value);
      } catch {
        return { json: null, error: `"${key}" phải là JSON hợp lệ (object/array).` };
      }
    } else {
      obj[key] = row.value;
    }
  }
  return { json: JSON.stringify(obj), error: null };
}

type ParamsEditorProps = {
  value: string | null;
  onChange: (next: string | null, error: string | null) => void;
  /** Empty-state label for the override editor ("Bỏ qua" when nothing is set). */
  emptyHint?: string;
  compact?: boolean;
};

export function ParamsEditor({ value, onChange, emptyHint, compact }: ParamsEditorProps) {
  const [mode, setMode] = useState<"rows" | "json">("rows");
  const [rows, setRows] = useState<ParamRow[]>(() => rowsFromJson(value));
  const [raw, setRaw] = useState<string>(() => (value ? JSON.stringify(JSON.parse(pretty(value)), null, 2) : ""));
  const [error, setError] = useState<string | null>(null);

  function pretty(v: string | null | undefined): string {
    if (!v) return "{}";
    try {
      return JSON.stringify(JSON.parse(v));
    } catch {
      return v;
    }
  }

  // Sync from outside (form reset / task load) — adjust-state-during-render,
  // the documented React pattern for derived resets (no cascading effect).
  const [lastValue, setLastValue] = useState(value);
  if (value !== lastValue) {
    setLastValue(value);
    setRows(rowsFromJson(value));
    setRaw(value ? JSON.stringify(JSON.parse(pretty(value)), null, 2) : "");
    setError(null);
  }

  function emit(nextRows: ParamRow[]) {
    setRows(nextRows);
    const { json, error: err } = serialize(nextRows);
    setError(err);
    onChange(json, err);
  }

  function emitRaw(text: string) {
    setRaw(text);
    const trimmed = text.trim();
    if (!trimmed) {
      setError(null);
      onChange(null, null);
      return;
    }
    try {
      const parsed = JSON.parse(trimmed);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        setError("Parameters phải là JSON object, ví dụ {\"batchSize\": 100}");
        return;
      }
      setError(null);
      onChange(JSON.stringify(parsed), null);
    } catch (e) {
      setError(`JSON không hợp lệ: ${e instanceof Error ? e.message : String(e)}`);
    }
  }

  const rowCount = rows.length;
  const hasRaw = raw.trim().length > 0;
  const isEmpty = mode === "rows" ? rowCount === 0 : !hasRaw;

  return (
    <div className="space-y-2">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-1 rounded-lg border border-stone-200 bg-stone-50 p-0.5">
          <button
            type="button"
            onClick={() => setMode("rows")}
            className={cn(
              "rounded-md px-2 py-1 text-[11px] font-medium transition",
              mode === "rows" ? "bg-white shadow-sm text-stone-800" : "text-stone-500 hover:text-stone-700",
            )}
          >
            Key / value
          </button>
          <button
            type="button"
            onClick={() => setMode("json")}
            className={cn(
              "inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] font-medium transition",
              mode === "json" ? "bg-white shadow-sm text-stone-800" : "text-stone-500 hover:text-stone-700",
            )}
          >
            <Braces className="h-3 w-3" /> JSON
          </button>
        </div>
        {mode === "rows" && (
          <Button
            type="button"
            variant="outline"
            size="sm"
            className="h-7 rounded-lg text-[11px]"
            onClick={() => emit([...rows, { key: "", type: "string", value: "" }])}
          >
            <Plus className="mr-1 h-3 w-3" /> Thêm tham số
          </Button>
        )}
      </div>

      {isEmpty && (
        <p className="rounded-lg border border-dashed border-stone-200 bg-stone-50/60 px-3 py-2 text-[11px] text-muted-foreground">
          {emptyHint ?? "Chưa có tham số nào. Task không có parameters sẽ chạy với runner mặc định."}
        </p>
      )}

      {mode === "rows" && rows.length > 0 && (
        <div className="space-y-1.5">
          {rows.map((row, index) => (
            <div key={index} className="flex items-start gap-1.5">
              <Input
                value={row.key}
                placeholder="key"
                className={cn("h-8 rounded-lg font-mono text-xs", compact ? "w-32" : "w-36")}
                onChange={(e) => {
                  const next = [...rows];
                  next[index] = { ...row, key: e.target.value };
                  emit(next);
                }}
              />
              <Select
                value={row.type}
                onValueChange={(v) => {
                  const next = [...rows];
                  next[index] = { ...row, type: v as ParamType, value: row.type === "boolean" ? "false" : row.value };
                  emit(next);
                }}
              >
                <SelectTrigger className="h-8 w-[86px] shrink-0 rounded-lg text-[11px]">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem value="string" className="text-xs">string</SelectItem>
                  <SelectItem value="number" className="text-xs">number</SelectItem>
                  <SelectItem value="boolean" className="text-xs">boolean</SelectItem>
                  <SelectItem value="json" className="text-xs">JSON</SelectItem>
                </SelectContent>
              </Select>
              {row.type === "boolean" ? (
                <div className="flex h-8 items-center rounded-lg border border-stone-200 px-3">
                  <Switch
                    checked={row.value === "true"}
                    onCheckedChange={(v) => {
                      const next = [...rows];
                      next[index] = { ...row, value: v ? "true" : "false" };
                      emit(next);
                    }}
                  />
                </div>
              ) : row.type === "json" ? (
                <Textarea
                  value={row.value}
                  placeholder='{"nested": true}'
                  rows={2}
                  className="min-h-8 flex-1 rounded-lg font-mono text-xs"
                  onChange={(e) => {
                    const next = [...rows];
                    next[index] = { ...row, value: e.target.value };
                    emit(next);
                  }}
                />
              ) : (
                <Input
                  value={row.value}
                  placeholder={row.type === "number" ? "0" : "giá trị"}
                  className="h-8 flex-1 rounded-lg font-mono text-xs"
                  onChange={(e) => {
                    const next = [...rows];
                    next[index] = { ...row, value: e.target.value };
                    emit(next);
                  }}
                />
              )}
              <Button
                type="button"
                variant="ghost"
                size="sm"
                className="h-8 w-8 shrink-0 rounded-lg p-0 text-stone-400 hover:text-red-600"
                onClick={() => emit(rows.filter((_, i) => i !== index))}
              >
                <Trash2 className="h-3.5 w-3.5" />
              </Button>
            </div>
          ))}
        </div>
      )}

      {mode === "json" && (
        <Textarea
          value={raw}
          onChange={(e) => emitRaw(e.target.value)}
          placeholder={'{\n  "batchSize": 200,\n  "source": "quan-han",\n  "apiTokenRef": "vault:price-import/token"\n}'}
          rows={6}
          className="rounded-lg font-mono text-xs"
        />
      )}

      {error && (
        <p className="rounded-lg border border-red-200 bg-red-50 px-2.5 py-1.5 text-[11px] leading-snug text-red-700">
          {error}
        </p>
      )}
      <p className="text-[10px] leading-relaxed text-muted-foreground">
        Secret không được lưu plain text — truyền tham chiếu (ví dụ <span className="font-mono">vault:...</span>).
        Giá trị key nhạy cảm (password/token/key...) sẽ được che thành <span className="font-mono">***MASKED***</span> khi lưu.
      </p>
    </div>
  );
}

/** Merge two parameter JSON objects (shallow) for the run-dialog preview. */
export function mergeParams(defaults: string | null, override: string | null): { json: string | null; error: string | null } {
  if (!defaults && !override) return { json: null, error: null };
  try {
    const base = defaults ? (JSON.parse(defaults) as Record<string, unknown>) : {};
    const over = override ? (JSON.parse(override) as Record<string, unknown>) : {};
    const merged = { ...base, ...over };
    return { json: JSON.stringify(merged), error: null };
  } catch (e) {
    return { json: null, error: e instanceof Error ? e.message : String(e) };
  }
}

/** Read-only preview of a parameters JSON (masked values shown as-is). */
export function ParamsPreview({ json, className }: { json: string | null; className?: string }) {
  const pretty = useMemo(() => {
    if (!json) return null;
    try {
      return JSON.stringify(JSON.parse(json), null, 2);
    } catch {
      return json;
    }
  }, [json]);
  if (!pretty) {
    return (
      <p className={cn("rounded-lg border border-dashed border-stone-200 px-2.5 py-2 text-[11px] text-muted-foreground", className)}>
        (không có tham số)
      </p>
    );
  }
  return (
    <pre
      className={cn(
        "max-h-40 overflow-auto rounded-lg border border-stone-200 bg-stone-50 px-2.5 py-2 font-mono text-[11px] leading-relaxed text-stone-700",
        className,
      )}
    >
      {pretty}
    </pre>
  );
}
