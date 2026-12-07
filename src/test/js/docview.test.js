// FR-154 → FR-158 / AC-81: what the reader page reads out of a formatted ticket document.
import assert from "node:assert/strict";
import { test } from "node:test";
import { acStatus, compareVersions, formatted, frontMatter, objects, sections } from "../../main/resources/static/assets/docview.js";

const v1 = `---
doc: analysis.md
format: 2
---

## Tóm tắt {#tom-tat}
Hoàn tiền một phần.

## Business rule {#br}
| Mã | Quy tắc |
|---|---|
| BR-1 | Tổng tiền hoàn không vượt quá 100% giá trị đơn |

## Tiêu chí nghiệm thu {#ac}
| Mã | Khi | Thì |
|---|---|---|
| AC-1 | Hoàn 30% | Hoàn 290.000đ |
| AC-2 | Hoàn > giới hạn | REFUND_LIMIT |
`;

test("front matter, sections without {#id}, home objects", () => {
  assert.deepEqual(frontMatter(v1).fields, { doc: "analysis.md", format: "2" });
  assert.equal(formatted(v1), true);
  assert.equal(formatted("# Cũ\n\n## Kết luận\nĐẠT"), false);
  assert.deepEqual(sections(v1).map((s) => [s.id, s.title]), [["tom-tat", "Tóm tắt"], ["br", "Business rule"], ["ac", "Tiêu chí nghiệm thu"]]);
  assert.deepEqual(objects("analysis.md", v1), { "BR-1": "Tổng tiền hoàn không vượt quá 100% giá trị đơn",
    "AC-1": "Hoàn 30% · Hoàn 290.000đ", "AC-2": "Hoàn > giới hạn · REFUND_LIMIT" });
  assert.deepEqual(objects("plan.md", v1), {}); // AC/BR are defined only in analysis.md
});

test("AC status from verify.md: pass, fail, not checked", () => {
  const verify = "| AC | test | kết quả |\n|---|---|---|\n| AC-1 | RefundTest.ok | đạt |\n| AC-2 | RefundTest.limit | không đạt |\n";
  assert.deepEqual(acStatus(verify), { "AC-1": "pass", "AC-2": "fail" });
  assert.equal(acStatus(verify)["AC-3"], undefined); // shown as "Chưa kiểm"
});

test("compare two versions in plain words, per section and per object", () => {
  const v2 = v1.replace("100% giá trị đơn", "50% giá trị đơn").replace("| AC-2 | Hoàn > giới hạn | REFUND_LIMIT |\n", "")
    + "\n## Câu hỏi đã chốt {#q}\n- Q-1: Phí cố định.\n";
  const changes = compareVersions("analysis.md", v1, v2);
  assert.deepEqual(changes, [
    { kind: "add", what: "Câu hỏi đã chốt", detail: "" },
    { kind: "edit", what: "BR-1", detail: "Tổng tiền hoàn không vượt quá 100% giá trị đơn → Tổng tiền hoàn không vượt quá 50% giá trị đơn" },
    { kind: "del", what: "AC-2", detail: "Hoàn > giới hạn · REFUND_LIMIT" },
    { kind: "add", what: "Q-1", detail: "Phí cố định." }]);
});
