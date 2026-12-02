import type { TaskDto } from "./batch-types";

/**
 * Job board tree, built from the JOB PACKAGE — not the task name.
 *
 * The backend parses `BEAN_CLASS` once (JobTaxonomy, single rule) and returns
 * `jobSite / jobSystem / jobFunction` on every TaskDto:
 *
 *   com.devhub.batch.api.demo.DemoHelloJob → site "DEMO" → system "GEN" → function "DemoHelloJob"
 *   com.devhub.batch.api.AA.A0.AAA0_0100   → site "AA"   → system "A0"  → function "AAA0_0100"
 *
 * Foreign classes fall into the "OTHER" site bucket so legacy tasks still
 * render; the fallbacks below only cover malformed/missing fields.
 */
export type FolderKind = "site" | "system" | "function";

export interface FolderCounts {
  done: number;
  scheduled: number;
  active: number;
  failed: number;
}

export interface FolderNode {
  key: string;
  label: string;
  kind: FolderKind;
  folders: FolderNode[];
  tasks: TaskDto[];
  counts: FolderCounts;
}

const DONE = new Set(["COMPLETED", "SUCCESS"]);
const SCHEDULED = new Set(["SCHEDULED"]);
const ACTIVE = new Set(["RUNNING", "PAUSED", "STOPPED", "CLAIMED", "DISPATCHED"]);
const FAILED = new Set(["ERROR", "TIMEOUT", "DEAD", "FAILED"]);

export function countBucket(status: string): keyof FolderCounts {
  if (DONE.has(status)) return "done";
  if (SCHEDULED.has(status)) return "scheduled";
  if (ACTIVE.has(status)) return "active";
  if (FAILED.has(status)) return "failed";
  return "active";
}

function emptyFolder(key: string, label: string, kind: FolderKind): FolderNode {
  return { key, label, kind, folders: [], tasks: [], counts: { done: 0, scheduled: 0, active: 0, failed: 0 } };
}

function getOrCreate(parent: FolderNode, label: string, kind: FolderKind): FolderNode {
  const key = `${parent.key}/${label}`;
  let found = parent.folders.find((f) => f.label === label);
  if (!found) {
    found = emptyFolder(key, label, kind);
    parent.folders.push(found);
  }
  return found;
}

function addCount(node: FolderNode, status: string): void {
  node.counts[countBucket(status)] += 1;
}

/** Class simple name — only used when the server-side function field is missing. */
function simpleClassName(beanClass: string | null): string | null {
  if (!beanClass) return null;
  const idx = beanClass.lastIndexOf(".");
  return idx >= 0 ? beanClass.slice(idx + 1) : beanClass;
}

function branchOf(task: TaskDto): { site: string; system: string; func: string } {
  const site = task.jobSite?.trim() || "OTHER";
  const system = task.jobSystem?.trim() || "GEN";
  const func =
    task.jobFunction?.trim() || simpleClassName(task.beanClass) || task.taskName;
  return { site, system, func };
}

/** Build the site → system → function folder tree from the job packages. */
export function buildBoard(tasks: TaskDto[]): FolderNode[] {
  const root: FolderNode = emptyFolder("", "root", "site");

  for (const task of tasks) {
    const { site, system, func } = branchOf(task);

    const siteNode = getOrCreate(root, site, "site");
    addCount(siteNode, task.status);
    const systemNode = getOrCreate(siteNode, system, "system");
    addCount(systemNode, task.status);
    const funcNode = getOrCreate(systemNode, func, "function");
    addCount(funcNode, task.status);
    funcNode.tasks.push(task);
  }

  sortBoard(root);
  return root.folders;
}

function sortBoard(node: FolderNode): void {
  node.folders.sort((a, b) => a.label.localeCompare(b.label));
  node.tasks.sort((a, b) => a.id - b.id);
  node.folders.forEach(sortBoard);
}

/** English badge labels used on the board (keeps the old console wording). */
export const BOARD_STATUS_LABEL: Record<string, string> = {
  SCHEDULED: "Scheduled",
  RUNNING: "Running",
  PAUSED: "Paused",
  STOPPED: "Stopped",
  ERROR: "Error",
  TIMEOUT: "Timeout",
  DEAD: "Dead",
  COMPLETED: "Completed",
  SUCCESS: "Success",
  FAILED: "Failed",
};

export function boardStatusLabel(status: string | null | undefined): string {
  if (!status) return "—";
  return BOARD_STATUS_LABEL[status] ?? status;
}

export function totalTasks(nodes: FolderNode[]): number {
  return nodes.reduce(
    (sum, n) => sum + n.tasks.length + totalTasks(n.folders),
    0,
  );
}
