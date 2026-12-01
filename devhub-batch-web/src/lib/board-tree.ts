import type { TaskDto } from "./batch-types";

/**
 * Job board tree, parsed from the system task naming convention:
 *
 *   GOA4_0200_Daily_Document_Reminder
 *   └─ site "GO" → module "A4" → system path "GOA4" → function folder "GOA4_0200"
 *
 * Names that do not match the convention fall back into a generic
 * "OTHER" site bucket so foreign tasks (ZZTEST_*, DEMO_*) still render.
 */
export const TASK_NAME_RE = /^([A-Z]{2})([A-Z0-9]{2})_(\d{4})_(.+)$/;

export type FolderKind = "site" | "module" | "system" | "function";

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

function getOrCreate(parent: FolderNode, label: string, kind: FolderKind, depthKeys: string): FolderNode {
  const key = `${parent.key}/${label}`;
  let found = parent.folders.find((f) => f.label === label);
  if (!found) {
    found = emptyFolder(key, label, kind);
    parent.folders.push(found);
  }
  void depthKeys;
  return found;
}

function addCount(node: FolderNode, status: string): void {
  node.counts[countBucket(status)] += 1;
}

/** Build the full site → module → system → function folder tree. */
export function buildBoard(tasks: TaskDto[]): FolderNode[] {
  const root: FolderNode = emptyFolder("", "root", "site");

  for (const task of tasks) {
    const match = TASK_NAME_RE.exec(task.taskName);
    let site: string;
    let module: string;
    let system: string;
    let func: string;
    if (match) {
      site = match[1];
      module = match[2];
      system = `${match[1]}${match[2]}`;
      func = `${match[1]}${match[2]}_${match[3]}`;
    } else {
      const head = task.taskName.split("_")[0] || "OTHER";
      site = head;
      module = "GEN";
      system = head;
      func = task.taskName;
    }

    const siteNode = getOrCreate(root, site, "site", site);
    addCount(siteNode, task.status);
    const moduleNode = getOrCreate(siteNode, module, "module", `${site}/${module}`);
    addCount(moduleNode, task.status);
    const systemNode = getOrCreate(moduleNode, system, "system", `${site}/${module}/${system}`);
    addCount(systemNode, task.status);
    const funcNode = getOrCreate(systemNode, func, "function", `${site}/${module}/${system}/${func}`);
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
