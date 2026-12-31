// BRD "devmap tự phát triển", S1 without a browser: which errors get "Báo lỗi devmap", what a blocked ticket and gate 2 say.
import assert from "node:assert/strict";
import { test } from "node:test";
import { blockedBy, fullCheckState, ticketStatus, updateQuestions } from "../../main/resources/static/assets/self.js";
import { isInternal, localTime } from "../../main/resources/static/assets/lib.js";

test("SELF-01: a 500 nobody handled is a fault to report, a refusal in plain words is not", () => {
  assert.ok(isInternal(500, { status: 500, error: "Internal Server Error", path: "/api/x" }));
  assert.ok(isInternal(500, { error: "disk", internal: true }));
  assert.ok(!isInternal(500, { error: "Còn thay đổi chưa commit", internal: false }));
  assert.ok(!isInternal(400, { error: "Chưa chọn repo" }));
  assert.match(localTime(), /^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d$/);
});

test("SD-09: the origin ticket names the devmap bug and says when the running build has the fix", () => {
  assert.equal(blockedBy(undefined), null);
  assert.deepEqual(blockedBy("devmap/BUG-3"), { project: "devmap", id: "BUG-3", fixed: false });
  assert.deepEqual(blockedBy("devmap/BUG-3 fixed"), { project: "devmap", id: "BUG-3", fixed: true });
});

test("SD-05: the whole check at gate 2: passed, running with its progress, not passed", () => {
  const review = { fullCheckAt: null };
  assert.equal(fullCheckState({ review, progress: null }).key, "self.fullNone");
  assert.deepEqual(fullCheckState({ review, progress: { since: "10:00", tests: 3, of: 90 } }),
    { key: "self.fullRunning", params: { n: 3, of: 90, at: "10:00" } });
  assert.equal(fullCheckState({ review: { fullCheckAt: "2026-12-31 10:00" }, progress: null }).key, "self.fullPassed");
});

test("SELF-19: pushed but not in the running build is not fixed", () => {
  assert.equal(ticketStatus({ status: "done", codeDone: true, running: false }), "self.notUpdated");
  assert.equal(ticketStatus({ status: "done", codeDone: true, running: true }), "status.done");
  assert.equal(ticketStatus({ status: "implement", codeDone: false, running: false }), "status.implement");
});

test("SD-26: an update whose data the running build cannot read is confirmed apart", () => {
  assert.deepEqual(updateQuestions({ id: "a", previous: false, dataProblem: null }).map((q) => q.key), ["self.updateConfirm"]);
  assert.deepEqual(updateQuestions({ id: "a", previous: false, dataProblem: "x" }).map((q) => q.key), ["self.updateConfirm", "self.dataConfirm"]);
  assert.deepEqual(updateQuestions({ id: "a", previous: true, dataProblem: null }).map((q) => q.key), ["self.rollbackConfirm"]);
});
