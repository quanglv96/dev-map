// BRD phase 3, the ticket page without a browser: BR-15 answers, BR-16 one thing to do, BR-19 / SYNC-50 parts, BR-23 / BR-25 brief.
import assert from "node:assert/strict";
import { test } from "node:test";
import { answers, levelOf, steps, todo } from "../../main/resources/static/assets/flow.js";
import { briefCases, changedSections, objects, requirementDoc } from "../../main/resources/static/assets/docview.js";
import { createRegions } from "../../main/resources/static/assets/regions.js";
import { approval } from "../../main/resources/static/assets/views/env.js";

const view = (status, items = [], extra = {}) => ({ ticketId: "A", status, activity: null, waitingOn: items.length ? "pmo" : "ai", waitingReason: null,
  waitingUntil: null, nextSteps: [], gateResult: "not_run", readOnly: null, pmoItems: items.map((kind, i) => ({ key: `${kind}:${i}`, kind, title: kind,
    detail: null, subject: null, since: "2026-12-29 10:00" })), ...extra });

test("BR-15 BR-17: the top of a ticket always says what goes on, whether the PMO is needed and what comes next", () => {
  const dev = answers(view("implement", [], { activity: { role: "DEV", text: "sửa OrderService.java", since: "x" }, nextSteps: ["verify", "wait_confirm"] }));
  assert.deepEqual(dev.now, { key: "head.doing", params: { who: { key: "head.work.DEV" }, what: "sửa OrderService.java" } });
  assert.deepEqual([dev.you.key, dev.next.key], ["you.no", "next.verify"]);
  const wait = answers(view("wait_approval", ["approve"], { nextSteps: ["ready"] }));
  assert.deepEqual([wait.now.key, wait.you, wait.next.key], ["head.approve", { key: "you.yes", params: { n: 1 } }, "next.ready"]);
  assert.equal(answers(view("done", [], { gateResult: "unchecked" })).now.key, "head.doneUnchecked");
  for (const status of ["new", "analysis", "wait_approval", "ready", "implement", "verify", "wait_confirm", "done", "paused", "cancelled"]) {
    const a = answers(view(status));
    assert.ok(a.now.key && a.you.key && a.next.key, status);
  }
});

test("BR-16: the server's order, all questions are one thing to do", () => {
  assert.deepEqual(todo(view("implement", ["question", "question", "env", "agent_error"])).map((i) => i.key), ["question:0", "env:2", "agent_error:3"]);
});

/** Just enough of an element for the parts. */
const part = () => ({ children: [], held: false, querySelector() { return this.held ? {} : null; } });

test("SYNC-50 BR-19: a new status redraws what shows it; the tab with the message being typed is not touched", () => {
  const parts = { head: part(), body: part() };
  const regions = createRegions(parts, (p, content) => { p.children = [content]; });
  const draw = (status, chat) => [regions.draw("head", { status }, () => `head ${status}`), regions.draw("body", chat, () => ({ typed: "" }))];
  assert.deepEqual(draw("implement", ["room"]), [true, true]);
  const form = parts.body.children[0];
  form.typed = "đang gõ dở";
  assert.deepEqual(draw("verify", ["room"]), [true, false]);
  assert.equal(parts.head.children[0], "head verify");
  assert.equal(parts.body.children[0], form);
  assert.equal(form.typed, "đang gõ dở");
});

test("BR-20: a part with a button waiting for the server is drawn after the answer", () => {
  const parts = { todo: part() };
  const regions = createRegions(parts, (p, content) => { p.children = [content]; });
  parts.todo.held = true;
  assert.equal(regions.draw("todo", 1, () => "a"), false);
  parts.todo.held = false;
  assert.equal(regions.draw("todo", 1, () => "a"), true);
});

const brief = (once, test1, rest = "") => `---
doc: brief.md
---

# Hoàn tiền

## 1. Tính năng này làm gì
- Hiện tại: chưa có

## 3. Case cần lưu ý khi code
| Mã | Case | Phải xử lý thế nào | Nếu bỏ sót | Test |
|---|---|---|---|---|
| AC-1 | Bấm hai lần | ${once} | Hoàn đôi | ${test1} |
| AC-2 | Chưa trả | Không hoàn | Mất tiền | Chờ |
${rest}
## 5. Cần bạn quyết
Không có
`;

test("BR-25: only what changed since the approved version; a result in the Test column is no change", () => {
  assert.equal(changedSections(brief("Hoàn một lần", "Chờ"), brief("Hoàn một lần", "[Đạt](evidence/a-gate.md)")).some((s) => s.changed), false);
  const parts = changedSections(brief("Hoàn một lần", "Chờ"), brief("Báo đã hoàn", "Chờ"));
  assert.deepEqual(parts.filter((s) => s.changed).map((s) => s.title), ["3. Case cần lưu ý khi code"]);
  const changed = parts.find((s) => s.changed);
  assert.deepEqual(changed.gone, ["AC-1 · Bấm hai lần · Hoàn một lần · Hoàn đôi"]);
  assert.equal(changed.had.has("ac2chưatrảkhônghoànmấttiền"), true);
});

test("BR-23 BR-24: results of the cases, and which document has them", () => {
  assert.deepEqual(briefCases(brief("x", "[Đạt](evidence/a-gate.md)")), [{ id: "AC-1", result: "pass" }, { id: "AC-2", result: "waiting" }]);
  assert.deepEqual(briefCases(brief("x", "[Chưa kiểm](evidence/a.md)")).map((c) => c.result), ["unchecked", "waiting"]);
  assert.equal(requirementDoc(["task.md", "brief.md"]), "brief.md");
  assert.equal(requirementDoc(["analysis.md", "plan.md"]), "analysis.md");
  assert.deepEqual(Object.keys(objects("brief.md", brief("x", "Chờ"))), ["AC-1", "AC-2"]);
});

test("BR-30 BR-34: the approval carries what the card showed and what the PMO typed, nothing else", () => {
  const needs = [{ key: "node:?web", kind: "node", name: "Node.js", version: null, items: ["web"] }, { key: "jdk:21", kind: "jdk", name: "JDK", version: "21", items: ["api"] },
    { key: "var:api:DB_URL", kind: "var", name: "DB_URL", version: null, items: [] }];
  const typed = { "node:?web": " 20 ", "var:api:DB_URL": "x", "jdk:21": "ignored" };
  assert.deepEqual(approval(needs, (k) => typed[k]), { keys: needs.map((n) => n.key), versions: { "web:node": "20" }, values: { "var:api:DB_URL": "x" } });
  assert.equal(answers(view("ready", [], { waitingOn: "env", waitingReason: "Đang cài JDK 21" })).now.params.why, "Đang cài JDK 21");
});

test("BR-41: a ticket without code shows its own steps and level", () => {
  const task = (work, status) => ({ status, riskLevel: "STANDARD", checks: work ? { flow: "assist", work } : {} });
  assert.deepEqual(steps(task("ASK", "analysis")).map((s) => s.step), ["analysis", "done"]);
  assert.deepEqual(steps(task("DOC", "wait_confirm")).map((s) => `${s.step}:${s.state}`), ["analysis:done", "confirm:now", "done:todo"]);
  assert.equal(steps(task(null, "analysis")).length, 6);
  assert.deepEqual([levelOf(task("SCAN", "analysis")), levelOf(task(null, "analysis"))], ["SCAN", "STANDARD"]);
  assert.equal(answers(view("analysis", [], { level: "DOC", nextSteps: ["wait_confirm"] })).next.key, "next.assist.wait_confirm");
});
