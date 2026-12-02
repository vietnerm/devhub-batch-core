import type { JobDescriptor, JobParamSpec } from "./batch-types";

/**
 * Client-side helpers mirroring JobTaxonomy.suggestFunctionCode (Java) for
 * form prefill. These are UI *suggestions* — the authoritative parse still
 * happens server-side; nothing here feeds the board tree.
 */

/** Same code pattern the backend (TaskJob.safeBatchCode) accepts. */
const CODE_RE = /^[A-Z]{2}[A-Z0-9_]{3,64}$/;

/**
 * Suggested FUNCTION_CODE for a new task of this job:
 * the function package segment when present (AAA0_0100), or the class name
 * when it already looks like a code. Empty string → operator types one.
 */
export function jobFunctionCodeSuggestion(job: JobDescriptor): string {
  const fn = job.branch.function ?? "";
  if (fn.includes("/")) {
    // Deeper package folded into a path (A1/AAA0_0100) — the last segment is
    // the function code segment.
    const candidate = (fn.split("/").pop() ?? "").toUpperCase();
    return CODE_RE.test(candidate) ? candidate : "";
  }
  // function == class simple name: only suggest when it is already code-like,
  // never mangle readable names like DemoHelloJob into DEMOHELLOJOB.
  return CODE_RE.test(fn) ? fn : "";
}

function coerceParamValue(raw: string, type: string): unknown {
  if (type === "number") {
    const n = Number(raw);
    return Number.isFinite(n) ? n : raw;
  }
  if (type === "boolean") return raw === "true" || raw === "1";
  return raw;
}

/**
 * Parameters JSON prefilled from the job's declared default values.
 * null when the job declares no defaults — the task keeps free-form JSON.
 */
export function jobDefaultsJson(job: JobDescriptor): string | null {
  const withDefaults = job.params.filter(
    (p: JobParamSpec) => p.defaultValue !== "" && !p.masked,
  );
  if (withDefaults.length === 0) return null;
  const entries = withDefaults.map(
    (p) => [p.name, coerceParamValue(p.defaultValue, p.type)] as const,
  );
  return JSON.stringify(Object.fromEntries(entries), null, 2);
}
