// FR-154 → FR-159: what the reader page reads out of a formatted ticket document (DocFormat on the server side). No DOM here, so
// node:test covers it; docs.js renders.

/** Object ids and the document that defines each kind (FR-135). */
export const REF = /\b(AC|BR|D|Q|R|T)-\d+\b/g;
export const HOME = { AC: "analysis.md", BR: "analysis.md", Q: "analysis.md", D: "plan.md", T: "plan.md", R: "plan.md" };

/** BR-24: the document with the cases of a ticket: brief.md, or analysis.md of a ticket from before. names: its documents. */
export const requirementDoc = (names) => (names.includes("analysis.md") ? "analysis.md" : "brief.md");

const isHome = (kind, name) => HOME[kind] === name || (kind === "AC" && name === "brief.md");

/** FR-159 default glossary; config.yml docs.glossary adds or replaces terms. */
export const GLOSSARY = {
  worktree: "Bản sao riêng của repo cho ticket này, để code đang làm không lẫn với nhánh khác.",
  contract: "Hợp đồng API giữa các service (OpenAPI, proto): đổi một bên thì bên gọi phải đổi theo.",
  mutation: "Kiểm thử đột biến: cố ý sửa sai code để xem test có bắt được không; điểm cao là test tốt.",
  "quality gate": "Bộ kiểm tra tự động trước khi xong: tách lớp, phân tích tĩnh, unit test.",
  "smoke test": "Chạy thử nhanh các chức năng chính sau khi dựng service.",
  "integration test": "Test chạy nhiều thành phần cùng lúc (service, DB, API thật).",
  regression: "Hồi quy: chức năng đang chạy đúng bị hỏng vì thay đổi mới.",
  idempotent: "Gọi nhiều lần cũng cho cùng kết quả như gọi một lần.",
  "base branch": "Nhánh nền mà nhánh ticket tách ra và sẽ gộp vào.",
  evidence: "Bằng chứng: log đầy đủ của lần chạy test hay gate, lưu trong thư mục evidence/ của ticket."
};

/** Front matter fields and the body without it. */
export function frontMatter(text) {
  const m = /^---\n([\s\S]*?)\n---\n*/.exec(text ?? "");
  if (!m) {
    return { fields: {}, body: text ?? "" };
  }
  const fields = Object.fromEntries(m[1].split("\n").map((l) => l.split(/:\s*/, 2)).filter((p) => p.length === 2));
  return { fields, body: text.slice(m[0].length) };
}

/** A document in the fixed layout: it has front matter and its sections carry {#id}. */
export const formatted = (text) => /^---\n/.test(text ?? "") && /^## .*\{#[\w-]+\}\s*$/m.test(text);

/** The ## sections in order: id, title (without {#id}), text. Text before the first one is dropped (title line). */
export function sections(text) {
  const out = [];
  let cur = null;
  let fence = false;
  for (const line of frontMatter(text).body.split("\n")) {
    if (line.startsWith("```")) {
      fence = !fence;
    }
    const m = fence ? null : /^## (.+?)\s*(?:\{#([\w-]+)\})?\s*$/.exec(line);
    if (m) {
      cur = { id: m[2] ?? slug(m[1]), title: m[1].trim(), lines: [] };
      out.push(cur);
    } else if (cur) {
      cur.lines.push(line);
    }
  }
  return out.map((s) => ({ id: s.id, title: s.title, text: s.lines.join("\n").trim() }));
}

const slug = (s) => s.normalize("NFD").replace(/\p{M}/gu, "").replace(/đ/g, "d").toLowerCase().replace(/[^a-z0-9]+/g, "-")
  .replace(/^-|-$/g, "");

/** Definitions in this document: a table row, bullet or ### heading that starts with an id whose home is this document. */
export function objects(name, text) {
  const out = {};
  for (const line of frontMatter(text).body.split("\n")) {
    const m = /^(?:\|\s*|[-*]\s+|###\s+)\**((AC|BR|D|Q|R|T)-\d+)\b/.exec(line);
    if (m && isHome(m[2], name) && !(m[1] in out)) {
      out[m[1]] = oneLine(line, m[1]);
    }
  }
  return out;
}

/** "| AC-1 | Hoàn 30% | Hoàn 290.000đ |" → "Hoàn 30% · Hoàn 290.000đ". */
export function oneLine(line, id) {
  return line.replace(/^[\s|#*-]+/, "").replace(/[\s|]+$/, "").replace(new RegExp(`^\\**${id}\\**[\\s:.|·–-]*`), "")
    .split(/\s*\|\s*/).filter(Boolean).join(" · ").replace(/\*\*/g, "").trim();
}

/** FR-157: AC → "pass" | "fail" | "none" from the AC → test table of verify.md (an AC verify.md does not name is "none"). */
export function acStatus(verify) {
  const out = {};
  for (const line of (verify ?? "").split("\n")) {
    if (!line.trim().startsWith("|")) {
      continue;
    }
    const ids = line.match(/\bAC-\d+\b/g) ?? [];
    const low = line.toLowerCase();
    const st = /không đạt|chưa đạt|\bfail|❌|✗/.test(low) ? "fail" : /đạt|\bpass|✅|✓/.test(low) ? "pass" : "none";
    ids.forEach((id) => {
      if (!(id in out) || st === "fail") {
        out[id] = st;
      }
    });
  }
  return out;
}

/**
 * FR-158: what changed between two versions, section by section and object by object, in plain words:
 * { kind: "add" | "del" | "edit", what, detail }; detail of an edited object is "old → new".
 */
export function compareVersions(name, before, after) {
  const out = [];
  const a = Object.fromEntries(sections(before).map((s) => [s.id, s]));
  const b = Object.fromEntries(sections(after).map((s) => [s.id, s]));
  const oa = objects(name, before);
  const ob = objects(name, after);
  for (const s of Object.values(b)) {
    if (!a[s.id]) {
      out.push({ kind: "add", what: s.title, detail: "" });
    } else if (a[s.id].text !== s.text) {
      const inside = [...Object.keys(oa), ...Object.keys(ob)].some((id) => (oa[id] !== ob[id]) && (s.text.includes(id) || a[s.id].text.includes(id)));
      if (!inside) {
        out.push({ kind: "edit", what: s.title, detail: "" });
      }
    }
  }
  for (const s of Object.values(a)) {
    if (!b[s.id]) {
      out.push({ kind: "del", what: s.title, detail: "" });
    }
  }
  for (const id of new Set([...Object.keys(oa), ...Object.keys(ob)])) {
    if (!(id in oa)) {
      out.push({ kind: "add", what: id, detail: ob[id] });
    } else if (!(id in ob)) {
      out.push({ kind: "del", what: id, detail: oa[id] });
    } else if (oa[id] !== ob[id]) {
      out.push({ kind: "edit", what: id, detail: `${oa[id]} → ${ob[id]}` });
    }
  }
  return out;
}

const cells = (line) => line.trim().replace(/^\||\|$/g, "").split(/(?<!\\)\|/);

/** Text without marks, links and spaces: the same line in Markdown and as drawn on the page gives the same key. */
export const plain = (text) => text.replace(/\[([^\]]*)\]\([^)]*\)/g, "$1").replace(/[^\p{L}\p{N}]+/gu, "").toLowerCase();

/** The lines of a section as { key, text }. The "Test" column is DevMap's (BR-23): a new result there is no change of the document. */
function lineKeys(text) {
  const out = [];
  let test = -1;
  let table = false;
  for (const line of text.split("\n")) {
    const row = line.trim().startsWith("|");
    if (!row) {
      table = false;
      const key = plain(line.replace(/^\s*\d+[.)]\s+/, ""));
      if (key) {
        out.push({ key, text: line.replace(/^\s*(?:[-*]|\d+[.)])\s+/, "").trim() });
      }
      continue;
    }
    const c = cells(line);
    if (!table) { // header
      table = true;
      test = c.findIndex((x) => plain(x) === "test");
      continue;
    }
    if (!/^[\s:|-]+$/.test(line)) {
      const kept = c.filter((_, i) => i !== test);
      out.push({ key: plain(kept.join("")), text: kept.map((x) => x.trim()).filter(Boolean).join(" · ") });
    }
  }
  return out;
}

/**
 * BR-25: the sections of a document next to the version read before: { id, title, text, changed, had, gone }. had: keys of the lines that
 * were there already; gone: lines that are no longer there. A section that was dropped comes last, with an empty text.
 */
export function changedSections(before, after) {
  const old = new Map(sections(before).map((s) => [s.id, s]));
  const out = sections(after).map((s) => {
    const then = lineKeys(old.get(s.id)?.text ?? "");
    const now = lineKeys(s.text);
    const had = new Set(then.map((l) => l.key));
    const has = new Set(now.map((l) => l.key));
    const gone = then.filter((l) => !has.has(l.key)).map((l) => l.text);
    const changed = !old.has(s.id) || gone.length > 0 || now.some((l) => !had.has(l.key));
    old.delete(s.id);
    return { ...s, changed, had, gone };
  });
  return [...out, ...[...old.values()].map((s) => ({ id: s.id, title: s.title, text: "", changed: true, had: new Set(),
    gone: lineKeys(s.text).map((l) => l.text) }))];
}

/** The cases of brief.md with what the "Test" column says: { id, result } with result pass | fail | unchecked | waiting. */
export function briefCases(text) {
  const says = { đạt: "pass", lỗi: "fail", chưakiểm: "unchecked" };
  return text.split("\n").filter((l) => /^\|\s*\**AC-\d+\b/.test(l.trim())).map((l) => {
    const c = cells(l);
    return { id: /AC-\d+/.exec(c[0])[0], result: says[plain(c.at(-1))] ?? "waiting" };
  });
}
