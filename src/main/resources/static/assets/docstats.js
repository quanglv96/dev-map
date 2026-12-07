// Figures of one ticket read from its documents (reader page): who did what in history.md, tokens, time per status, tests.
// Pure functions, no DOM: tested by src/test/js/docstats.test.js.

const LINE = /^- (\d{4}-\d{2}-\d{2} \d{2}:\d{2}) · (\S+) · (.*)$/;
const TOKENS = /token vào (\d+) \(cache đọc \d+\), ra (\d+)/;
const MOVE = /Chuyển trạng thái (\w+) → (\w+)/;

const minutes = (at) => Date.parse(at.replace(" ", "T")) / 60000;

/**
 * history.md lines "- yyyy-MM-dd HH:mm · ACTOR · text" (TaskService/AgentService write them).
 * now: "yyyy-MM-dd HH:mm" closing the time of the current status (defaults to the last line).
 */
export function historyStats(text, now) {
  const byActor = {};
  const tokens = {};
  const moves = [];
  let errors = 0;
  let first = null;
  let last = null;
  for (const line of (text ?? "").split("\n")) {
    const m = LINE.exec(line.trim());
    if (!m) {
      continue;
    }
    const [, at, actor, rest] = m;
    first ??= at;
    last = at;
    byActor[actor] = (byActor[actor] ?? 0) + 1;
    const tk = TOKENS.exec(rest);
    if (tk) {
      const sum = tokens[actor] ?? { in: 0, out: 0 };
      tokens[actor] = { in: sum.in + Number(tk[1]), out: sum.out + Number(tk[2]) };
    }
    if (rest.includes("(lỗi)")) {
      errors++;
    }
    const mv = MOVE.exec(rest);
    if (mv) {
      moves.push({ at, actor, from: mv[1], to: mv[2] });
    }
  }
  const end = now ?? last;
  const timeIn = {};
  moves.forEach((mv, i) => {
    const until = moves[i + 1]?.at ?? end;
    const spent = Math.max(0, minutes(until) - minutes(mv.at));
    timeIn[mv.to] = (timeIn[mv.to] ?? 0) + spent;
  });
  const span = first && end ? Math.max(0, minutes(end) - minutes(first)) : 0;
  return { byActor, tokens, moves, errors, first, last, timeIn, span };
}

/** tests.md tables: one row per gate step, the result cell says "đạt" or "không đạt (n)". */
export function testStats(text) {
  let pass = 0;
  let fail = 0;
  for (const line of (text ?? "").split("\n")) {
    if (!line.trim().startsWith("|")) {
      continue;
    }
    const cells = line.split("|").map((c) => c.trim().toLowerCase());
    if (cells.some((c) => c.startsWith("không đạt"))) {
      fail++;
    } else if (cells.includes("đạt")) {
      pass++;
    }
  }
  return { pass, fail };
}

// Java/TS/JS/Python/Go declarations: "def x(", "func (r T) x(", "function x(", "<type> x(" not ending in ";", "x(...) {".
const DECL = new RegExp([
  String.raw`\b(?:def|func|function)\s+(?:\([^)]*\)\s*)?(\w+)\s*\(`,
  String.raw`^\s*(?!(?:return|new|else|throw|await)\b)(?:[\w<>[\],.?]+\s+)+(\w+)\s*\([^;]*$`,
  String.raw`^\s*(\w+)\s*\([^)]*\)\s*\{\s*$`].join("|"));
const NOT_FN = new Set(["if", "for", "while", "switch", "catch", "synchronized", "return"]);

function declName(line) {
  const m = DECL.exec(line);
  const name = m && (m[1] ?? m[2] ?? m[3]);
  return name && !NOT_FN.has(name) ? name : null;
}

/**
 * Functions touched by a unified diff, per file: the last declaration seen above (or on) each changed line.
 * ponytail: regex over the hunk only (3 lines of context), so an edit deep inside a long function whose header is out of the hunk
 * is not named; ask the Java index / tree-sitter for the enclosing symbol if that matters.
 */
export function changedFunctions(diff) {
  const out = new Map();
  let file = null;
  let current = null;
  for (const line of (diff ?? "").split("\n")) {
    if (line.startsWith("diff --git ")) {
      file = line.split(" b/").pop();
      current = null;
    } else if (line.startsWith("@@")) {
      current = declName(line.replace(/^@@.*?@@/, "")); // git's section heading, when the diff has one
    } else if (file && !line.startsWith("+++") && !line.startsWith("---") && "+- ".includes(line[0] ?? "x")) {
      current = declName(line.slice(1)) ?? current;
      if (line[0] !== " " && current) {
        out.set(file, (out.get(file) ?? new Set()).add(current));
      }
    }
  }
  return [...out].map(([f, names]) => ({ file: f, names: [...names] }));
}

/** "95 phút" → "1 h 35"; days past 24 h. */
export function duration(mins) {
  const m = Math.round(mins);
  if (m < 60) {
    return `${m}′`;
  }
  const h = Math.floor(m / 60);
  return h < 24 ? `${h}h${String(m % 60).padStart(2, "0")}` : `${Math.floor(h / 24)}d ${h % 24}h`;
}
