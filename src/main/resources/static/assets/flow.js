// CR-04 §10: what the PMO sees of a ticket — group in the task list, color, plain-language label, progress steps.
import { WAITS_FOR_PMO, isClosed } from "./lib.js";

/** FR-100 blocking flags (same list as Task.Flags.blocking() on the server). */
export function blocking(task) {
  if (isClosed(task)) {
    return [];
  }
  const f = task.flags ?? {};
  return [f.needsPmo ? "needs_pmo" : null, f.agentError ? "agent_error" : null, f.envUnavailable ? "env_unavailable" : null,
    f.fileOverlap?.length ? "file_overlap" : null, f.baseConflict ? "base_conflict" : null, f.syncConflict ? "sync_conflict" : null]
    .filter(Boolean);
}

/**
 * "Cần bạn": a gate waits for the PMO, a blocking flag is up (agent_error once the retries are spent) or the agent asked the PMO
 * something. A session that failed and is being retried is not on the PMO yet (10.8).
 */
export function needsYou(task, activity = {}) {
  return !isClosed(task) && (WAITS_FOR_PMO.includes(task.status) || blocking(task).length > 0 || Boolean(activity.questions?.[task.id]));
}

/**
 * Since when the ticket waits for the PMO: the oldest blocking flag, else the last update.
 * ponytail: `updated` also moves on other writes while waiting; the exact time of the move is in GET /tasks/{id} (since).
 */
export function waitingSince(task) {
  const f = task.flags ?? {};
  const times = [f.agentError, f.envUnavailable, f.baseConflict, f.syncConflict].filter(Boolean).map((b) => b.since);
  return [...times, task.updated].filter(Boolean).sort()[0] ?? "";
}

/** "yyyy-MM-dd HH:mm" (local time on the server machine) → hours waited. */
export function hoursSince(stamp, now = new Date()) {
  const t = new Date(stamp.replace(" ", "T"));
  return Number.isNaN(t.getTime()) ? 0 : Math.floor((now - t) / 3600000);
}

/** D-112: closed and not reopened for 10 days (same rule as Task.dormant() on the server): the list shows its title only. */
export function dormant(task, now = new Date()) {
  return ["done", "cancelled"].includes(task.status) && blocking(task).length === 0 && hoursSince(task.updated ?? "", now) >= 240;
}

export const GROUPS = ["needs", "working", "paused", "done", "cancelled"];

/** FR-117 group of the task list. */
export function groupOf(task, activity) {
  if (task.status === "done" || task.status === "cancelled" || task.status === "paused") {
    return task.status;
  }
  return needsYou(task, activity) ? "needs" : "working";
}

/** FR-117 order: "Cần bạn" longest wait first (FR-119), other groups newest first as the server sends them. */
export function grouped(tasks, activity) {
  const out = Object.fromEntries(GROUPS.map((g) => [g, []]));
  tasks.forEach((x) => out[groupOf(x, activity)].push(x));
  out.needs.sort((a, b) => waitingSince(a).localeCompare(waitingSince(b)));
  return out;
}

/** 10.1 (6) fixed colors: wait = yellow (decide), block = red (fix), ai = grey (AI working), ok = green (done). */
export function tone(task, activity) {
  if (blocking(task).length) {
    return "block";
  }
  if (WAITS_FOR_PMO.includes(task.status) || activity?.questions?.[task.id]) {
    return "wait";
  }
  return { done: "ok", paused: "idle", cancelled: "idle" }[task.status] ?? "ai";
}

/** i18n key of the plain-language label (10.1 (4)): never the internal code. */
export function displayKey(task, activity) {
  return tone(task, activity) === "block" ? "disp.blocked" : activity?.questions?.[task.id] ? "disp.questions" : `disp.${task.status}`;
}

export const STEPS = ["analysis", "approval", "implement", "verify", "confirm", "done"];
const AT = { new: 0, analysis: 0, wait_approval: 1, ready: 2, implement: 2, verify: 3, wait_confirm: 4, done: 6 };
const ROUND = { analysis: "analysis", implement: "implement", verify: "verify" };

/**
 * FR-122 progress bar: [{ step, state: done | now | todo | skipped, rounds }]. Paused and cancelled tickets show where they
 * stopped; a LIGHT ticket never approved skips "Chốt giải pháp"; rounds > 1 → "Triển khai ×2".
 */
export function steps(task, rounds = {}) {
  const status = task.status === "paused" || task.status === "cancelled" ? task.previousStatus ?? "analysis" : task.status;
  const at = AT[status] ?? 0;
  const light = task.riskLevel === "LIGHT" && !task.approvalRound && status !== "wait_approval";
  return STEPS.map((step, i) => ({
    step,
    state: step === "approval" && light ? "skipped" : i < at ? "done" : i === at ? "now" : "todo",
    rounds: ROUND[step] ? rounds[ROUND[step]] ?? 0 : 0
  }));
}

/** "AC đạt 5/6": AC ids of analysis.md that have a verify.md row pointing to an evidence/ file (same rule as FR-112). */
export function acProgress(analysis, verify) {
  const ids = [...new Set(analysis.match(/\bAC-\d+\b/g) ?? [])];
  const proven = new Set(verify.split("\n").filter((l) => l.trim().startsWith("|") && /evidence\/[\w-]+\.md/.test(l))
    .flatMap((l) => l.match(/\bAC-\d+\b/g) ?? []));
  return { total: ids.length, passed: ids.filter((x) => proven.has(x)).length };
}

/**
 * FR-127 action bar: exactly the buttons of table 10.7 for the current status, nothing greyed out (AC-71).
 * The server lists the moves (TaskService.actions); Done adds "Báo bug · Bổ sung logic".
 */
export function actionButtons(status, actions) {
  if (status === "done") {
    return ["reportBug", "addLogic"];
  }
  return actions.map((a) => (a.feedback ? `reject.${status}` : a.pmoGate ? `approve.${status}` : a.to === "analysis" ? "restore" : a.to));
}

/** D-106: a question whose answer is "skip the gate"; same rule as GATE_QUESTION in ProposalService. */
export const gateQuestion = (q) => /\bgate\b/i.test(q) && /bỏ qua|skip|waive/i.test(q);

/** Badge of gate_result: [i18n key, css class]. A skipped gate never reads as passed (SYNC-35). */
export const gateBadge = (gate) => ({ pass: ["gatePassed", "done"], unchecked: ["gateUnchecked", "wait_approval"],
  fail: ["gateFailed", "cancelled"] })[gate] ?? ["gateNotPassed", "wait_approval"];
