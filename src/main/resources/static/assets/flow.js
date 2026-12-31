// CR-04 §10: what the PMO sees of a ticket — group in the task list, color, plain-language label, progress steps.
// Everything about "what is going on" is read from the ticket's summary (TicketView, server side): nothing is derived from flags here.
import { isClosed } from "./lib.js";
import { needsPmo } from "./store.js";

const asks = (view) => view.pmoItems.filter((i) => i.kind === "question").length;

/** Something other than an AI step or a decision stops the ticket: shown red. */
const BLOCKS = ["env", "agent_error", "base_conflict", "sync_conflict", "overlap", "needs_pmo", "dependency", "stalled"];

/** Since when the oldest thing waits for the PMO. */
export function waitingSince(view) {
  return view.pmoItems.filter((i) => i.kind !== "start").map((i) => i.since).filter(Boolean).sort()[0] ?? view.updatedAt ?? "";
}

/** "yyyy-MM-dd HH:mm" (local time on the server machine) → hours waited. */
export function hoursSince(stamp, now = new Date()) {
  const t = new Date(stamp.replace(" ", "T"));
  return Number.isNaN(t.getTime()) ? 0 : Math.floor((now - t) / 3600000);
}

/** D-112: closed and not reopened for 10 days (same rule as Task.dormant() on the server): the list shows its title only. */
export function dormant(task, now = new Date()) {
  return isClosed(task) && hoursSince(task.updated ?? "", now) >= 240;
}

export const GROUPS = ["needs", "working", "paused", "done", "cancelled"];

/** FR-117 group of the task list. */
export const groupOf = (view) => (["done", "cancelled", "paused"].includes(view.status) ? view.status : needsPmo(view) ? "needs" : "working");

/** FR-117 order: "Cần bạn" longest wait first (FR-119), other groups newest first as the server sends them. */
export function grouped(views) {
  const out = Object.fromEntries(GROUPS.map((g) => [g, []]));
  views.forEach((v) => out[groupOf(v)].push(v));
  out.needs.sort((a, b) => waitingSince(a).localeCompare(waitingSince(b)));
  return out;
}

/** 10.1 (6) fixed colors: wait = yellow (decide), block = red (fix), ai = grey (AI working), ok = green (done). */
export function tone(view) {
  const first = view.pmoItems[0];
  if (["done", "paused", "cancelled"].includes(view.status)) {
    return view.status === "done" ? "ok" : "idle";
  }
  return !first || first.kind === "start" || first.kind === "jira" ? "ai" : BLOCKS.includes(first.kind) ? "block" : "wait";
}

/**
 * BR-17 / BR-18: the one line that says what goes on or what the ticket waits for: { key, params }. why = the server's plain words
 * for what cannot be known here (which ticket holds the repo, the reason of a block).
 */
export function headline(view) {
  if (["done", "paused", "cancelled"].includes(view.status)) {
    return { key: `head.${view.status}`, params: {} };
  }
  const n = asks(view);
  if (n) {
    return { key: "head.questions", params: { n } };
  }
  if (view.waitingOn === "quota") {
    return { key: "head.quota", params: { at: view.waitingUntil } };
  }
  if (view.waitingOn === "queue" || view.waitingOn === "env" && !view.pmoItems.length) {
    return { key: "head.queue", params: { why: view.waitingReason } };
  }
  if (view.waitingOn === "ai") {
    return view.activity ? { key: `head.work.${view.activity.role}`, params: {} }
      : view.waitingUntil ? { key: "head.retry", params: { at: view.waitingUntil } } : { key: "head.next", params: {} };
  }
  const first = view.pmoItems[0];
  return first ? { key: `head.${first.kind}`, params: { why: first.detail ?? "", what: first.title } } : { key: `head.${view.status}`, params: {} };
}

/**
 * BR-15: the three lines on top of a ticket, whatever its state: what goes on now, whether the PMO is needed, what comes next. Each is
 * { key, params }; next.step is a status code.
 */
export function answers(view) {
  const doing = view.activity?.text;
  // the server's words already name who works when there is nothing more concrete to say ("Dev đang làm việc")
  const now = /^(SA|Dev) /.test(doing ?? "") ? { key: "head.queue", params: { why: doing } } : doing ? { key: "head.doing", params: { who: { key: `head.work.${view.activity.role}` }, what: doing } }
    : view.status === "done" && view.gateResult === "unchecked" ? { key: "head.doneUnchecked", params: {} } : headline(view);
  const tasks = todo(view);
  const you = view.readOnly ? { key: "you.readOnly", params: { machine: view.readOnly.machine } }
    : tasks.length ? { key: "you.yes", params: { n: tasks.length } } : { key: "you.no", params: {} };
  const step = view.nextSteps?.[0];
  const words = view.level && ["ASK", "DOC", "SCAN"].includes(view.level) && ["analysis", "wait_confirm", "done"].includes(step) ? `next.assist.${step}` : `next.${step}`;
  return { now, you, next: view.status === "cancelled" || !step ? { key: "next.none", params: {} } : { key: words, params: {} } };
}

/** BR-16: what the PMO has to do, most important first (the server's order); all questions together are one thing to do. */
export function todo(view) {
  const asked = view.pmoItems.findIndex((i) => i.kind === "question");
  return view.pmoItems.filter((i, at) => i.kind !== "question" || at === asked);
}

/** What the tab title and icon say about a ticket: its line and a color, null when there is nothing to say. */
export function workState(view) {
  if (view.activity) {
    return { ...headline(view), cls: view.activity.role.toLowerCase() };
  }
  return needsPmo(view) ? { ...headline(view), cls: tone(view) === "block" ? "error" : "pmo" } : null;
}

export const STEPS = ["analysis", "approval", "implement", "verify", "confirm", "done"];
const AT = { new: 0, analysis: 0, wait_approval: 1, ready: 2, implement: 2, verify: 3, wait_confirm: 4, done: 6 };
const ROUND = { analysis: "analysis", implement: "implement", verify: "verify" };

/** BRD §9.1: ASK, DOC, SCAN for work without code, else the risk level of the code ticket. */
export const LEVELS = ["ASK", "DOC", "SCAN", "LIGHT", "STANDARD", "DEEP"];
export const isAssist = (task) => task.checks?.flow === "assist";
export const levelOf = (task) => (isAssist(task) ? task.checks.work ?? "ASK" : task.riskLevel);

/**
 * FR-122 progress bar: [{ step, state: done | now | todo | skipped, rounds }]. Paused and cancelled tickets show where they
 * stopped; a LIGHT ticket never approved skips "Chốt giải pháp"; rounds > 1 → "Triển khai ×2".
 */
export function steps(task, rounds = {}) {
  const status = task.status === "paused" || task.status === "cancelled" ? task.previousStatus ?? "analysis" : task.status;
  const at = AT[status] ?? 0;
  const light = task.riskLevel === "LIGHT" && !task.approvalRound && status !== "wait_approval";
  const assist = isAssist(task);
  const mine = assist ? STEPS.filter((s) => ["analysis", "done"].includes(s) || s === "confirm" && levelOf(task) !== "ASK") : STEPS;
  return mine.map((step) => [step, STEPS.indexOf(step)]).map(([step, i]) => ({
    step,
    state: step === "approval" && light && !assist ? "skipped" : i < at ? "done" : i === at ? "now" : "todo",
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

/** BR-01: whether the server lists this button for the ticket now. */
export const allows = (view, code) => view.allowedActions.includes(code);

/** FR-127 action bar: the buttons of table 10.7 the ticket's summary lists now, nothing greyed out (AC-71);
 * decisions are on the card, and while one waits the table has no "Tạm dừng". */
const BAR = ["pause", "resume", "restore", "report_bug", "add_logic"];
export const barButtons = (view) => BAR.filter((code) => allows(view, code) && !(code === "pause" && allows(view, "reject")));

/** The button an item of "Việc cần bạn" stands for; null = its own endpoint decides. Not listed now (a push is under way): no buttons. */
export const itemAction = (kind, assist) => ({ approve: "approve", confirm: assist ? "accept" : "push", question: "answer", start_dev: "implement",
  start: "analyze", stalled: "continue" })[kind] ?? null;

/** D-106: a question whose answer is "skip the gate"; same rule as GATE_QUESTION in ProposalService. */
export const gateQuestion = (q) => /\bgate\b/i.test(q) && /bỏ qua|skip|waive/i.test(q);

/** Badge of gate_result: [i18n key, css class]. A skipped gate never reads as passed (SYNC-35). */
export const gateBadge = (gate) => ({ pass: ["gatePassed", "done"], unchecked: ["gateUnchecked", "wait_approval"],
  fail: ["gateFailed", "cancelled"] })[gate] ?? ["gateNotPassed", "wait_approval"];
