// Reader page figures from ticket documents.
import assert from "node:assert/strict";
import { test } from "node:test";
import { changedFunctions, duration, historyStats, testStats } from "../../main/resources/static/assets/docstats.js";

const history = `# Nhật ký – FEAT-003

- 2026-12-02 08:41 · PMO · Tạo ticket FEAT
- 2026-12-02 08:41 · SA · Chuyển trạng thái new → analysis · bảng CR-04 §7
- 2026-12-02 08:41 · SA · Trả lời câu #2 (lỗi), token vào 0 (cache đọc 0), ra 0
- 2026-12-02 09:11 · SA · Trả lời câu #3, token vào 1200 (cache đọc 1000), ra 300
- 2026-12-02 09:41 · SA · Chuyển trạng thái analysis → wait_approval
- 2026-12-02 10:00 · DEV · Trả lời câu #4, token vào 50 (cache đọc 0), ra 5`;

test("history: actions and tokens per actor, agent errors, time per status", () => {
  const s = historyStats(history);
  assert.deepEqual(s.byActor, { PMO: 1, SA: 4, DEV: 1 });
  assert.deepEqual(s.tokens, { SA: { in: 1200, out: 300 }, DEV: { in: 50, out: 5 } });
  assert.equal(s.errors, 1);
  assert.deepEqual(s.moves.map((m) => m.to), ["analysis", "wait_approval"]);
  assert.deepEqual(s.timeIn, { analysis: 60, wait_approval: 19 });
  assert.equal(s.span, 79);
  assert.equal(historyStats(history, "2026-12-02 11:41").timeIn.wait_approval, 120);
});

test("history: empty or missing document gives zeros", () => {
  const s = historyStats(undefined);
  assert.deepEqual(s.byActor, {});
  assert.equal(s.span, 0);
});

test("tests.md: gate rows counted by result", () => {
  const md = "| Bước | Lệnh | Kết quả |\n| --- | --- | --- |\n| layering | x | đạt |\n| static | y | đạt |\n| unit_test | z | không đạt (1) |";
  assert.deepEqual(testStats(md), { pass: 2, fail: 1 });
});

test("diff: changed functions per file", () => {
  const diff = `diff --git a/src/OrderService.java b/src/OrderService.java
--- a/src/OrderService.java
+++ b/src/OrderService.java
@@ -10,6 +10,7 @@
   public Order create(OrderRequest req) {
     validate(req);
-    return repo.save(req);
+    Order o = repo.save(req);
+    return o;
   }
@@ -40,3 +41,4 @@
   private static List<Item> items(Order o) throws IOException {
+    log.info("x");
     if (o == null) {
diff --git a/web/app.js b/web/app.js
--- a/web/app.js
+++ b/web/app.js
@@ -1,2 +1,3 @@
 export async function load(id) {
+  return api(id);
diff --git a/README.md b/README.md
@@ -1 +1 @@
-old
+new`;
  assert.deepEqual(changedFunctions(diff), [
    { file: "src/OrderService.java", names: ["create", "items"] },
    { file: "web/app.js", names: ["load"] }]);
  assert.deepEqual(changedFunctions(""), []);
});

test("duration labels", () => {
  assert.equal(duration(5), "5′");
  assert.equal(duration(95), "1h35");
  assert.equal(duration(60 * 26), "1d 2h");
});
