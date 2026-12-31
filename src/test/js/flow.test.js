// CR-04 §10 UI rules without a browser: AC-70 grouping and order, AC-71 action buttons, FR-122 progress steps.
// Runs in mvn verify (npm test) with the project-local Node.
import assert from "node:assert/strict";
import { test } from "node:test";
import { acProgress, allows, barButtons, itemAction, dormant, gateQuestion, grouped, headline, steps, tone, workState }
  from "../../main/resources/static/assets/flow.js";
import { needsPmo } from "../../main/resources/static/assets/store.js";

const task = (id, status, extra = {}) => ({ id, status, riskLevel: "STANDARD", approvalRound: 0, updated: "2026-11-16 10:00",
  flags: { fileOverlap: [], dependsOn: [], skippedSteps: [] }, ...extra });
/** A TicketView as GET /views sends it. */
const view = (ticketId, status, items = [], extra = {}) => ({ ticketId, title: ticketId, revision: 1, status, activity: null,
  waitingOn: items.length ? "pmo" : "ai", waitingReason: null, waitingUntil: null, updatedAt: "2026-11-16 10:00", blockers: [],
  pmoItems: items.map((i) => ({ key: i.kind, title: i.kind, detail: null, since: "2026-11-16 10:00", ...i })), ...extra });

test("D-112: only a closed ticket untouched for 10 days shows by title only", () => {
  const now = new Date("2026-11-27T10:00");
  assert.equal(dormant(task("A", "done"), now), true);
  assert.equal(dormant(task("B", "done", { updated: "2026-11-20 10:00" }), now), false);
  assert.equal(dormant(task("C", "analysis"), now), false);
});

test("AC-70: 'Cần bạn' first, longest wait on top; blocked and asking tickets join it", () => {
  const list = [
    view("A", "implement"),
    view("B", "wait_confirm", [{ kind: "confirm", since: "2026-11-16 09:00" }]),
    view("C", "wait_approval", [{ kind: "approve", since: "2026-11-16 08:00" }]),
    view("D", "implement", [{ kind: "agent_error", since: "2026-11-16 07:00" }]),
    view("E", "analysis", [{ kind: "question" }]),
    view("F", "done"), view("G", "paused"), view("H", "cancelled"), view("I", "new", [{ kind: "start" }])];
  const g = grouped(list);
  assert.deepEqual(Object.keys(g), ["needs", "working", "paused", "done", "cancelled"]);
  assert.deepEqual(g.needs.map((x) => x.ticketId), ["D", "C", "B", "E"]);
  assert.deepEqual(g.working.map((x) => x.ticketId), ["A", "I"]);
  assert.equal(needsPmo(list[8]), false); // not started yet: no reminder
  assert.deepEqual([3, 1, 0, 5].map((i) => tone(list[i])), ["block", "wait", "ai", "ok"]);
});

test("BR-17: the line names what the ticket waits for, not the step it sits in", () => {
  assert.deepEqual(headline(view("A", "analysis", [{ kind: "question" }, { kind: "question" }])), { key: "head.questions", params: { n: 2 } });
  assert.equal(headline(view("A", "implement", [], { activity: { role: "DEV", text: "sửa A.java", since: "x" } })).key, "head.work.DEV");
  assert.deepEqual(headline(view("A", "implement", [], { waitingOn: "quota", waitingUntil: "2026-12-29 13:10" })),
    { key: "head.quota", params: { at: "2026-12-29 13:10" } });
  assert.equal(headline(view("A", "ready", [], { waitingOn: "queue", waitingReason: "Chờ tới lượt, thứ 2: B đang làm" })).params.why,
    "Chờ tới lượt, thứ 2: B đang làm");
  assert.equal(headline(view("A", "implement", [{ kind: "stalled" }])).key, "head.stalled");
  assert.equal(headline(view("A", "paused", [], { waitingOn: "none" })).key, "head.paused");
  assert.equal(workState(view("A", "implement")), null);
  assert.equal(workState(view("A", "implement", [{ kind: "env" }])).cls, "error");
});

test("AC-71 BR-01: the action bar is what the summary lists, in the order of table 10.7, nothing else", () => {
  const bar = (...allowedActions) => barButtons({ allowedActions });
  assert.deepEqual(bar("pull_base", "implement", "pause", "finish", "cancel", "force_status"), ["pause"]);
  assert.deepEqual(bar("approve", "reject", "pause", "finish"), []); // on the card
  assert.deepEqual(bar("report_bug", "add_logic", "force_status"), ["report_bug", "add_logic"]);
  assert.deepEqual(bar("resume", "finish"), ["resume"]);
  assert.deepEqual(bar("restore", "force_status"), ["restore"]);
  assert.deepEqual(bar(), []); // being pushed, or held by another machine
});

test("BR-01: a decision on the card has its button only while the summary lists it", () => {
  assert.equal(itemAction("confirm", false), "push");
  assert.equal(itemAction("confirm", true), "accept");
  assert.equal(itemAction("agent_error", false), null);
  assert.equal(allows({ allowedActions: ["push"] }, itemAction("confirm", false)), true);
  assert.equal(allows({ allowedActions: [] }, itemAction("approve", false)), false);
});

test("FR-122: steps, LIGHT skips approval, rounds, paused shows where it stopped", () => {
  const s = steps(task("A", "verify"), { implement: 2, verify: 1 });
  assert.deepEqual(s.map((x) => x.state), ["done", "done", "done", "now", "todo", "todo"]);
  assert.equal(s[2].rounds, 2);
  const light = steps(task("B", "implement", { riskLevel: "LIGHT" }));
  assert.equal(light[1].state, "skipped");
  assert.equal(steps(task("C", "wait_approval", { riskLevel: "LIGHT" }))[1].state, "now"); // re-approval of a LIGHT ticket
  assert.equal(steps(task("D", "paused", { previousStatus: "implement" }))[2].state, "now");
  assert.ok(steps(task("E", "done")).every((x) => x.state === "done"));
});

test("AC đạt: AC rows of verify.md that point to an evidence file", () => {
  const analysis = "## AC\n- AC-1 a\n- AC-2 b\n- AC-3 c";
  const verify = "| AC | Bằng chứng |\n|---|---|\n| AC-1 | evidence/2026-gate.md |\n| AC-2 | chưa có |\n| AC-3 | evidence/x-test.md |";
  assert.deepEqual(acProgress(analysis, verify), { total: 3, passed: 2 });
});

test("D-106: only a question about skipping the gate gets the button", () => {
  assert.ok(gateQuestion('Gate fio-service: bấm "Bỏ qua gate", hay làm ticket riêng?'));
  assert.ok(!gateQuestion("Bỏ qua đơn đã huỷ khi gọi API gateway?"));
  assert.ok(!gateQuestion("Gate chạy bằng Maven hay Gradle?"));
});
