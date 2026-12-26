// CR-04 §10 UI rules without a browser: AC-70 grouping and order, AC-71 action buttons, FR-122 progress steps.
// Runs in mvn verify (npm test) with the project-local Node.
import assert from "node:assert/strict";
import { test } from "node:test";
import { acProgress, actionButtons, dormant, gateQuestion, grouped, needsYou, steps, tone } from "../../main/resources/static/assets/flow.js";

const task = (id, status, extra = {}) => ({ id, status, riskLevel: "STANDARD", approvalRound: 0, updated: "2026-11-16 10:00",
  flags: { fileOverlap: [], dependsOn: [], skippedSteps: [] }, ...extra });

test("D-112: only a closed ticket untouched for 10 days shows by title only", () => {
  const now = new Date("2026-11-27T10:00");
  assert.equal(dormant(task("A", "done"), now), true);
  assert.equal(dormant(task("B", "done", { updated: "2026-11-20 10:00" }), now), false);
  assert.equal(dormant(task("C", "analysis"), now), false);
});

test("AC-70: 'Cần bạn' first, longest wait on top; blocked and asking tickets join it", () => {
  const list = [
    task("A", "implement"),
    task("B", "wait_confirm", { updated: "2026-11-16 09:00" }),
    task("C", "wait_approval", { updated: "2026-11-16 08:00" }),
    task("D", "implement", { flags: { fileOverlap: [], agentError: { reason: "x", since: "2026-11-16 07:00" } } }),
    task("E", "analysis"),
    task("F", "done"), task("G", "paused"), task("H", "cancelled")];
  const g = grouped(list, { questions: { E: 1 } });
  assert.deepEqual(Object.keys(g), ["needs", "working", "paused", "done", "cancelled"]);
  assert.deepEqual(g.needs.map((x) => x.id), ["D", "C", "B", "E"]);
  assert.deepEqual(g.working.map((x) => x.id), ["A"]);
  assert.equal(needsYou(task("X", "implement", { flags: { needsPmo: "3 lần tự sửa" } })), true);
  assert.equal(tone(list[3], {}), "block");
  assert.equal(tone(list[1], {}), "wait");
  assert.equal(tone(list[0], {}), "ai");
  assert.equal(tone(list[5], {}), "ok");
  // 10.8: a failed session being retried stays with the AI; only the agent_error flag after the retries reaches the PMO
  assert.equal(needsYou(list[0], { failed: ["A"] }), false);
  assert.equal(tone(list[0], { failed: ["A"] }), "ai");
});

test("AC-71: action bar = table 10.7 for every status, nothing else", () => {
  const a = (to, pmoGate = false, feedback = false) => ({ to, pmoGate, feedback });
  // the actions as TaskService.actions sends them
  assert.deepEqual(actionButtons("implement", [a("paused")]), ["paused"]);
  assert.deepEqual(actionButtons("wait_approval", [a("ready", true), a("analysis", false, true)]),
    ["approve.wait_approval", "reject.wait_approval"]);
  assert.deepEqual(actionButtons("wait_confirm", [a("done", true), a("implement", false, true)]),
    ["approve.wait_confirm", "reject.wait_confirm"]);
  assert.deepEqual(actionButtons("done", []), ["reportBug", "addLogic"]);
  assert.deepEqual(actionButtons("paused", [a("resume")]), ["resume"]);
  assert.deepEqual(actionButtons("cancelled", [a("analysis")]), ["restore"]);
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
