// Reader page (localhost:7070/<project>/docs/<ticket>), opened in its own browser tab: every document of one ticket in the left nav,
// plus an overview page with the figures read from them (AC, tests, code, tokens, time per status). One document shows at a time on
// the right; its headings open as a table of contents under it in the nav. Editing (analysis, plan, summary) and versions + diff
// (FR-09) sit in the head of each document.
import { applyI18n, mountLangSwitch, t } from "./i18n.js";
import { acProgress, gateBadge, levelOf } from "./flow.js";
import { changedFunctions, duration, historyStats, testStats } from "./docstats.js";
import { GLOSSARY, HOME, REF, acStatus, changedSections, compareVersions, formatted, objects, requirementDoc, sections } from "./docview.js";
import { api, diffView, el, fill, markdown, setFavicon, showError } from "./lib.js";
import { jiraChip } from "./views/jira.js";
import { markChanged } from "./views/brief.js";

applyI18n();
mountLangSwitch(document.getElementById("lang"));
document.getElementById("print").addEventListener("click", () => window.print());

const [, projectName, , ticketId] = location.pathname.split("/").map(decodeURIComponent);
const base = `/api/projects/${encodeURIComponent(projectName)}/tasks/${encodeURIComponent(ticketId)}`;
const main = document.getElementById("main");
const nav = document.getElementById("nav");
nav.setAttribute("aria-label", t("reader.jump"));

/** Nav pages that show several documents one after the other; the overview page also carries the figures and the code. */
const GROUPS = [
  { key: "overview", docs: ["task.md", "summary.md", "spec.json"] },
  { key: "analysis", docs: ["brief.md", "analysis.md"] },
  { key: "plan", docs: ["plan.md", "verify.md"] },
  { key: "log", docs: ["history.md", "changes.md"] }];
const GROUPED = GROUPS.flatMap((g) => g.docs);
/** Read up front (grouped documents and the figures of the overview); every other document is read when opened. */
const PRELOAD = [...GROUPED, "tests.md"];
/** What the PMO may edit; of the two requirement documents only the one this ticket has (BR-24). */
const editable = (n) => ["plan.md", "summary.md"].includes(n) || n === requirementDoc(page?.detail.docs ?? []);

const read = (name) => api(`${base}/doc?name=${encodeURIComponent(name)}`).catch(() => null);
const anchor = (name) => `doc-${name.replace(/[^\w-]/g, "-")}`;
const label = (name) => (t(`reader.doc.${name}`) === `reader.doc.${name}` ? name : `${t(`reader.doc.${name}`)} · ${name}`);
const fmt = (n) => n.toLocaleString();

function tile(value, caption, extra) {
  return el("div", { class: "stat" }, el("div", { class: "stat-value" }, value), el("div", { class: "stat-label" }, caption), extra);
}

/** Thin bar for a part of a whole (AC proven, gate steps passed). */
function meter(part, whole, cls = "") {
  const pct = whole ? Math.round((part / whole) * 100) : 0;
  return el("div", { class: "meter", role: "img", "aria-label": `${pct}%`, title: `${part}/${whole} · ${pct}%` },
    el("span", { class: cls, style: `width:${pct}%` }));
}

/** One-series horizontal bars; the value is printed beside each bar, so the numbers read without the chart. */
function bars(title, entries, show = fmt) {
  const rows = entries.filter(([, v]) => v > 0);
  if (!rows.length) {
    return null;
  }
  const max = Math.max(...rows.map(([, v]) => v));
  return el("figure", { class: "chart" }, el("figcaption", {}, title),
    rows.map(([k, v]) => el("div", { class: "bar-row", title: `${k}: ${show(v)}` },
      el("span", { class: "bar-key" }, k),
      el("span", { class: "bar-track" }, el("span", { class: "bar", style: `width:${Math.max(2, (v / max) * 100)}%` })),
      el("span", { class: "bar-value" }, show(v)))));
}

function overview(task, docs, stats, dev) {
  const { ac, tests, hist } = stats;
  const tokenSum = Object.values(hist.tokens).reduce((s, x) => s + x.in + x.out, 0);
  const commits = dev.repos.reduce((s, r) => s + r.commits.length, 0);
  const files = dev.repos.reduce((s, r) => s + r.files.length + r.uncommitted.length, 0);
  const evidence = docs.filter((n) => n.startsWith("evidence/")).length;
  const facts = [
    [t("type"), task.type], [t("reader.status"), t(`status.${task.status}`)],
    [t("reader.risk"), task.riskLevel ? t(`risk.${levelOf(task)}`) : "–"],
    [t("reader.version"), `v${task.version} · ${t("reader.approved")} ${task.approvalRound} · ${t("reader.reopened")} ${task.reopened}`],
    [t("reader.repos"), task.repos?.join(", ") || "–"], [t("reader.branch"), task.branch || "–"],
    [t("reader.created"), task.created], [t("reader.updated"), task.updated]];
  return el("section", { id: "overview", class: "doc reader-section" },
    el("h2", { class: "clamp3", title: task.title ?? "" }, `${task.id} · ${task.title ?? ""}`),
    el("dl", { class: "facts" }, facts.map(([k, v]) => [el("dt", {}, k), el("dd", {}, v ?? "–")])),
    el("div", { class: "stats" },
      tile(ac.total ? `${ac.passed}/${ac.total}` : "–", t("reader.ac"), ac.total ? meter(ac.passed, ac.total, "ok") : null),
      tile(tests.pass + tests.fail ? `${tests.pass}/${tests.pass + tests.fail}` : "–", t("reader.gate"),
        tests.pass + tests.fail ? meter(tests.pass, tests.pass + tests.fail, tests.fail ? "bad" : "ok") : null),
      tile(fmt(commits), t("reader.commits")), tile(fmt(files), t("reader.files")),
      tile(fmt(tokenSum), t("reader.tokens")), tile(hist.span ? duration(hist.span) : "–", t("reader.elapsed")),
      tile(fmt(hist.errors), t("reader.agentErrors")), tile(`${docs.length}`, t("reader.docCount"), evidence ? el("div",
        { class: "stat-label" }, t("reader.evidence", { n: evidence })) : null)),
    el("div", { class: "charts" },
      bars(t("reader.byActor"), Object.entries(hist.byActor).sort((a, b) => b[1] - a[1])),
      bars(t("reader.tokensByActor"), Object.entries(hist.tokens).map(([k, v]) => [k, v.in + v.out]).sort((a, b) => b[1] - a[1])),
      bars(t("reader.timeIn"), Object.entries(hist.timeIn).map(([k, v]) => [t(`status.${k}`), v]), duration),
      bars(t("reader.versions"), Object.entries(stats.versions).map(([k, v]) => [k, v]))),
    hist.moves.length ? el("details", { class: "timeline", "data-key": "timeline" }, el("summary", {}, t("reader.timeline", { n: hist.moves.length })),
      el("ol", {}, hist.moves.map((m) => el("li", {}, el("span", { class: "muted" }, `${m.at} · ${m.actor} · `),
        `${t(`status.${m.from}`)} → `, el("strong", {}, t(`status.${m.to}`)))))) : null);
}

function codeSection(dev, functions) {
  if (!dev.repos.length) {
    return null;
  }
  const short = (sha) => (sha ? sha.slice(0, 8) : "–");
  return el("section", { id: "code", class: "doc reader-section" }, el("h2", {}, t("codeSection")),
    dev.repos.map((r) => el("div", { class: "repo-block" },
      el("h3", {}, r.repo),
      el("p", { class: "small" }, el("code", {}, r.branch), ` ← ${r.baseBranch} @ ${short(r.baseCommit)} · head ${short(r.head)} · `,
        el("span", { class: r.gate === "pass" ? "ok" : "muted" }, t(gateBadge(r.gate)[0])),
        r.pushedHead ? ` · push ${short(r.pushedHead)}` : ""),
      r.commits.length ? [el("h4", {}, `${t("reader.commits")} (${r.commits.length})`), el("ul", {}, r.commits.map((c) => el("li",
        { class: "path" }, c)))] : null,
      r.files.length + r.uncommitted.length ? [el("h4", {}, `${t("reader.files")} (${r.files.length + r.uncommitted.length})`),
        el("ul", {}, r.files.map((f) => el("li", { class: "path" }, f)),
          r.uncommitted.map((f) => el("li", { class: "path" }, f, el("span", { class: "muted" }, ` (${t("reader.uncommitted")})`))))]
        : null,
      functions[r.repo]?.length ? [el("h4", {}, `${t("reader.functions")} (${functions[r.repo].reduce((s, f) => s + f.names.length, 0)})`),
        el("ul", {}, functions[r.repo].map((f) => el("li", {}, el("span", { class: "path" }, f.file), " · ",
          f.names.map((n, i) => [i ? ", " : "", el("code", {}, `${n}()`)]))))] : null)));
}

/** spec.json as a key → value table; anything not JSON shows raw. */
function specView(content) {
  try {
    const spec = JSON.parse(content);
    return el("table", { class: "spec" }, Object.entries(spec).map(([k, v]) => el("tr", {}, el("th", {}, k),
      el("td", {}, Array.isArray(v) ? (v.length ? el("ul", {}, v.map((x) => el("li", {}, typeof x === "string" ? x
        : JSON.stringify(x)))) : "–") : typeof v === "object" && v !== null ? el("pre", {}, JSON.stringify(v, null, 2)) : String(v)))));
  } catch {
    return el("pre", {}, content);
  }
}

function body(name, content) {
  if (sourceMode) {
    return el("pre", { class: "plain" }, content); // FR-160: the Markdown as stored
  }
  if (name === "spec.json") {
    return specView(content);
  }
  if (name === "task.md") {
    return el("pre", { class: "plain" }, content);
  }
  return formatted(content) ? formattedView(name, content) : decorate(markdown(content), name);
}

/** FR-160: "Xem nguồn" in the top bar, remembered. */
let sourceMode = localStorage.getItem("devmap.reader.source") === "1";
const sourceBox = document.getElementById("source");
sourceBox.checked = sourceMode;
sourceBox.addEventListener("change", () => {
  sourceMode = sourceBox.checked;
  localStorage.setItem("devmap.reader.source", sourceMode ? "1" : "0");
  if (page) {
    show(true).catch((err) => showError(main, err));
  }
});

/** FR-155: sections the PMO folded, per ticket. */
const FOLD = `devmap.folded.${projectName}/${ticketId}`;
const folded = () => new Set(JSON.parse(localStorage.getItem(FOLD) ?? "[]"));
function remember(key, open) {
  const set = folded();
  if (open) {
    set.delete(key);
  } else {
    set.add(key);
  }
  localStorage.setItem(FOLD, JSON.stringify([...set]));
}

/** FR-155: the first section (Tóm tắt, or Trạng thái of summary.md) always open; every other one folds and stays as left. */
function formattedView(name, content) {
  const box = el("div", { class: "md doc-formatted" });
  sections(content).forEach((sec, i) => {
    const head = el("h2", {}, sec.title);
    const inner = markdown(sec.text);
    if (i === 0) {
      box.append(el("div", { class: "doc-sec doc-summary" }, head, inner));
      return;
    }
    const key = `${name}#${sec.id}`;
    const fold = el("details", { class: "doc-sec doc-fold", "data-fold": key }, el("summary", {}, head), inner);
    fold.open = !folded().has(key);
    fold.addEventListener("toggle", () => remember(key, fold.open));
    box.append(fold);
  });
  return decorate(box, name);
}

/** Definitions of AC/BR/Q (analysis.md) and D/T/R (plan.md) for the hover text of the id chips. */
function definitions() {
  const req = requirementDoc(page?.detail.docs ?? []);
  return { ...objects(req, page?.docs[req]?.content ?? ""), ...objects("plan.md", page?.docs["plan.md"]?.content ?? "") };
}

/** A chip clicked whose definition is in another document: opened after that document shows (show()). */
let pendingRef = null;

function jump(id) {
  const target = document.getElementById(`obj-${id}`);
  if (target) {
    target.scrollIntoView({ block: "center" });
    target.classList.add("flash");
    setTimeout(() => target.classList.remove("flash"), 1500);
    return;
  }
  pendingRef = id;
  const kind = id.split("-")[0];
  location.hash = anchor(kind === "AC" ? requirementDoc(page.detail.docs) : HOME[kind]);
}

/**
 * FR-156: ids become small chips (hover: the definition, click: jump to it), the defining row gets the anchor. FR-157: the AC table
 * gets a status column from verify.md. FR-159: the first use of a glossary term explains itself on hover.
 */
function decorate(box, name) {
  const defs = definitions();
  box.querySelectorAll("tr, li, h3").forEach((row) => {
    const m = /^\s*\**((AC|BR|D|Q|R|T)-\d+)\b/.exec(row.textContent);
    if (m && (HOME[m[2]] === name || (m[2] === "AC" && name === "brief.md")) && !document.getElementById(`obj-${m[1]}`) && !box.querySelector(`#obj-${m[1]}`)) {
      row.id = `obj-${m[1]}`;
    }
  });
  if (name === "plan.md") {
    jiraColumn(box);
  }
  if (name === "analysis.md") {
    const status = acStatus(page?.docs["verify.md"]?.content ?? "");
    box.querySelectorAll("table").forEach((table) => {
      const rows = [...table.querySelectorAll("tbody tr")];
      if (!rows.some((r) => /^AC-\d+$/.test(r.cells[0]?.textContent.trim() ?? ""))) {
        return;
      }
      table.querySelector("thead tr")?.append(el("th", {}, t("reader.acStatus")));
      rows.forEach((r) => {
        const id = r.cells[0]?.textContent.trim();
        const st = /^AC-\d+$/.test(id) ? status[id] ?? "none" : null;
        r.append(el("td", {}, st ? el("span", { class: `ac-status ${st}` }, t(`reader.ac.${st}`)) : ""));
      });
    });
  }
  const glossary = { ...GLOSSARY, ...(page?.glossary ?? {}) };
  const explained = new Set();
  const walker = document.createTreeWalker(box, NodeFilter.SHOW_TEXT, {
    acceptNode: (n) => (n.parentElement.closest("code, pre, a, abbr, .ref") ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT)
  });
  const texts = [];
  while (walker.nextNode()) {
    texts.push(walker.currentNode);
  }
  const terms = Object.keys(glossary).sort((a, b) => b.length - a.length).map((x) => x.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"));
  const pattern = new RegExp(`${REF.source}${terms.length ? `|\\b(?:${terms.join("|")})\\b` : ""}`, "gi");
  for (const node of texts) {
    const text = node.textContent;
    const parts = [];
    let last = 0;
    for (const m of text.matchAll(pattern)) {
      const word = m[0];
      const isRef = /^(AC|BR|D|Q|R|T)-\d+$/.test(word);
      const term = isRef ? null : Object.keys(glossary).find((k) => k.toLowerCase() === word.toLowerCase());
      if (!isRef && (!term || explained.has(term))) {
        continue;
      }
      parts.push(text.slice(last, m.index));
      if (isRef) {
        parts.push(el("a", { class: "ref", href: `#obj-${word}`, title: defs[word] ?? t("reader.noDef"), onclick: (e) => {
          e.preventDefault();
          jump(word);
        } }, word));
      } else {
        explained.add(term);
        parts.push(el("abbr", { title: glossary[term] }, word));
      }
      last = m.index + word.length;
    }
    if (parts.length) {
      parts.push(text.slice(last));
      node.replaceWith(...parts.filter((x) => x !== ""));
    }
  }
  return box;
}

/** PROMPT_JIRA FR-182: the Jira column of the T-n table as chips that open each sub-task; hidden while the integration is off. */
function jiraColumn(box) {
  box.querySelectorAll("table").forEach((table) => {
    const col = [...table.querySelectorAll("thead th")].findIndex((th) => th.textContent.trim().toLowerCase() === "jira");
    if (col < 0) {
      return;
    }
    table.querySelectorAll("tr").forEach((r) => {
      const cell = r.cells[col];
      const key = cell?.textContent.trim();
      if (!page?.jira?.enabled) {
        cell?.remove();
      } else if (cell?.tagName === "TD" && /^[A-Z][A-Z0-9_]+-\d+$/.test(key)) {
        cell.replaceChildren(jiraChip(page.jira, key));
      }
    });
  });
}

/** FR-154: the front matter as a header card in plain words; technical fields stay hidden. */
function headerCard(doc) {
  if (!formatted(doc?.content ?? "") || !page) {
    return null;
  }
  const task = page.task;
  const item = (key, value) => el("span", {}, el("span", { class: "muted" }, `${t(key)}: `), value);
  return el("div", { class: "doc-card row small" }, item("reader.card.type", task.type),
    item("reader.card.status", el("span", { class: `badge ${task.status}` }, t(`status.${task.status}`))),
    task.riskLevel ? item("reader.card.risk", t(`risk.${levelOf(task)}`)) : null,
    item("reader.card.repos", task.repos?.length ? task.repos.join(", ") : "–"),
    item("reader.card.version", `v${doc.versions || 1}`));
}

/** FR-158: two versions compared section by section and id by id, in plain words; the line diff stays one click away. */
function changesView(name, before, after, lineDiff) {
  const changes = compareVersions(name, before, after);
  const word = { add: t("reader.cmp.add"), del: t("reader.cmp.del"), edit: t("reader.cmp.edit") };
  const out = el("div", { class: "doc-compare" }, changes.length
    ? el("ul", {}, changes.map((c) => el("li", { class: `cmp-${c.kind}` }, el("strong", {}, `${word[c.kind]} ${c.what}`),
      c.detail ? `: ${c.detail}` : "")))
    : el("p", { class: "muted" }, t("reader.cmp.none")));
  out.append(el("button", { type: "button", class: "link small", onclick: async () => {
    out.replaceChildren(diffView(await lineDiff() || "(=)"));
  } }, t("reader.cmp.lines")));
  return out;
}

/** While a document is open in the editor the live refresh waits, so typing is not wiped. */
let editing = false;
let refreshLater = false;

function docSection(name, doc) {
  const out = el("div");
  const tools = el("span", { class: "row small" });
  if (editable(name)) {
    tools.append(el("button", { type: "button", class: "link", onclick: () => edit() }, t("edit")));
  }
  if (doc && doc.versions > 1) {
    const options = () => Array.from({ length: doc.versions }, (_, i) => el("option", { value: i + 1 }, `v${i + 1}`));
    const from = el("select", {}, options());
    const to = el("select", {}, options());
    to.value = String(doc.versions);
    tools.append(el("span", { class: "muted" }, `${t("versions")}:`), from, el("span", { class: "muted" }, "↔"), to,
      el("button", { type: "button", class: "link", onclick: async () => {
        const version = (n) => api(`${base}/doc/version?name=${encodeURIComponent(name)}&n=${n}`).then((x) => x.content);
        const [before, after] = await Promise.all([version(from.value), version(to.value)]);
        out.replaceChildren(changesView(name, before, after, async () => (await api(`${base}/doc/diff?name=${encodeURIComponent(name)}`
          + `&from=${from.value}&to=${to.value}`)).diff));
      } }, t("compare")));
  }
  const content = el("div", {}, doc ? body(name, doc.content) : el("p", { class: "muted" }, t("noDoc")));
  return el("section", { id: anchor(name), class: "doc reader-section" },
    el("div", { class: "reader-head" }, el("h2", {}, label(name)),
      doc?.versions > 0 ? el("span", { class: "muted small" }, `v${doc.versions}`) : null, el("span", { class: "spacer" }), tools),
    headerCard(doc), out, content);

  function edit() {
    editing = true;
    const area = el("textarea", { class: "editor", rows: 20, value: doc?.content ?? "" });
    const status = el("div");
    const done = () => {
      editing = false;
      if (refreshLater) {
        refreshLater = false;
        refresh();
      }
    };
    out.replaceChildren(area, status, el("div", { class: "row" },
      el("button", { type: "button", class: "primary", onclick: async () => {
        try {
          const saved = await api(`${base}/doc?name=${encodeURIComponent(name)}`, { method: "PUT", body: { content: area.value } });
          editing = false;
          refreshLater = false;
          await load(true);
          if (saved.maskedCount > 0) {
            document.getElementById(anchor(name))?.querySelector(".reader-head")
              ?.after(el("p", { class: "warn" }, t("masked", { n: saved.maskedCount })));
          }
        } catch (err) {
          showError(status, err);
        }
      } }, t("save")),
      el("button", { type: "button", class: "link", onclick: () => {
        out.replaceChildren();
        done();
      } }, t("cancel"))));
    content.replaceChildren();
  }
}

const groupLabel = (key) => t(`reader.group.${key}`);

/** Page state of the last load: the ticket, its figures and the documents read so far. */
let page = null;

async function load(refresh = false) {
  const [detail, info, dev] = await Promise.all([api(base), api(`/api/projects/${encodeURIComponent(projectName)}`),
    api(`${base}/dev`).catch(() => ({ repos: [] }))]);
  const task = detail.task;
  document.title = `${task.id} · ${t("reader.title")}`;
  setFavicon(info.config.color);
  document.getElementById("project-dot").style.background = info.config.color;
  const back = document.getElementById("back");
  back.href = `/${encodeURIComponent(projectName)}#task=${encodeURIComponent(task.id)}`;
  back.textContent = projectName;
  document.getElementById("ticket-name").textContent = `/ ${task.id}`;

  const names = PRELOAD.filter((n) => detail.docs.includes(n));
  const docs = Object.fromEntries((await Promise.all(names.map(read))).map((d, i) => [names[i], d]).filter(([, d]) => d));
  const text = (n) => docs[n]?.content ?? "";
  const now = new Date();
  const stamp = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}-${String(now.getDate()).padStart(2, "0")} `
    + `${String(now.getHours()).padStart(2, "0")}:${String(now.getMinutes()).padStart(2, "0")}`;
  const open = !["done", "cancelled"].includes(task.status);
  const stats = {
    ac: acProgress(text(requirementDoc(detail.docs)), text("verify.md")),
    tests: testStats(text("tests.md")),
    hist: historyStats(text("history.md"), open ? stamp : undefined),
    versions: Object.fromEntries(Object.entries(docs).filter(([, d]) => d.versions > 0).map(([n, d]) => [n, d.versions]))
  };
  // functions touched per repo, read from the ticket's diff (overview page, under the code)
  const diffs = await Promise.all(dev.repos.map((r) => api(`${base}/dev/diff?repo=${encodeURIComponent(r.repo)}`)
    .then((d) => changedFunctions(d.diff)).catch(() => [])));
  const functions = Object.fromEntries(dev.repos.map((r, i) => [r.repo, diffs[i]]));
  const next = { task, detail, dev, stats, docs, functions, glossary: info.config.docs?.glossary, jira: info.config.jira };
  const req = requirementDoc(detail.docs);
  const seen = page?.docs[req];
  if (refresh && seen && docs[req] && docs[req].versions > seen.versions && current().docs.includes(req)) {
    newVersion(next, req, seen.content); // BR-19: what the PMO is reading is not replaced under their eyes
    return;
  }
  page = next;
  await show(refresh);
}

/** "Có bản mới [Xem phần thay đổi]" over the document being read; the click shows it with the changed lines marked. */
function newVersion(next, name, before) {
  document.getElementById("new-version")?.remove();
  main.prepend(el("p", { id: "new-version", class: "card note new-version", role: "status" }, t("brief.newVersion"), " ",
    el("button", { type: "button", class: "link", onclick: async () => {
      page = next;
      await show(true);
      changedSections(before, next.docs[name].content).forEach((s) => markChanged(document.getElementById(anchor(name)), s));
    } }, t("brief.seeChanges"))));
}

/**
 * The nav page named by the URL hash: a group (#group-plan), a document (#doc-plan-md, opens its group scrolled to it) or a
 * heading (#doc-plan-md--2). Defaults to the overview group.
 */
function current() {
  const hash = decodeURIComponent(location.hash.slice(1));
  const group = GROUPS.find((g) => hash === `group-${g.key}`);
  if (group) {
    return { key: group.key, group, docs: group.docs, target: null };
  }
  const name = page.detail.docs.find((n) => hash === anchor(n) || hash.startsWith(`${anchor(n)}--`));
  const of = name ? GROUPS.find((g) => g.docs.includes(name)) : GROUPS[0];
  return of ? { key: of.key, group: of, docs: of.docs, target: name ? hash : null } : { key: name, group: null, docs: [name], target: null };
}

/** Shows the chosen page on the right and its table of contents under it in the nav. */
async function show(refresh) {
  const cur = current();
  await Promise.all(cur.docs.filter((n) => page.detail.docs.includes(n) && !(n in page.docs))
    .map(async (n) => { page.docs[n] = await read(n); }));
  // a refresh keeps what the PMO was reading: scroll position and the folded parts they opened
  const opened = new Set([...main.querySelectorAll("details[open][data-key]")].map((d) => d.dataset.key));
  const top = main.scrollTop;
  const sections = cur.docs.filter((n) => page.detail.docs.includes(n) || editable(n)).map((n) => docSection(n, page.docs[n]));
  if (cur.key === "overview") {
    // PMO's request first, then the figures, summary and spec, then the code with the functions touched
    const request = page.detail.docs.includes("task.md") ? sections.shift() : null;
    fill(main, request, overview(page.task, page.detail.docs, page.stats, page.dev), sections, codeSection(page.dev, page.functions));
  } else {
    fill(main, sections.length ? sections : el("p", { class: "muted" }, t("noDoc")));
  }
  const heads = [...main.querySelectorAll(".reader-section > .reader-head h2, .reader-section > h2, .md h1, .md h2, .md h3")];
  const toc = heads.map((h, i) => {
    const sec = h.closest(".reader-section");
    if (!h.closest(".md")) {
      return { id: sec.id, text: h.textContent, level: 1 };
    }
    h.id = `${sec.id}--${i}`;
    return { id: h.id, text: h.textContent, level: Number(h.tagName[1]) + 1 };
  });
  main.querySelectorAll("details[data-key]").forEach((d) => { d.open = opened.has(d.dataset.key); });

  const item = (key, href, text) => el("li", { class: key === cur.key ? "active" : "" },
    el("a", { href, "aria-current": key === cur.key ? "page" : null }, text),
    key === cur.key && toc.length ? el("ul", { class: "reader-toc" }, toc.map((h) => el("li", { class: `lvl${Math.min(h.level, 3)}` },
      el("a", { href: `#${h.id}`, onclick: (e) => {
        e.preventDefault(); // the hash names the page; a heading only scrolls
        document.getElementById(h.id)?.scrollIntoView();
      } }, h.text)))) : null);
  const shown = GROUPS.filter((g) => g.key === "overview" || g.docs.some((n) => page.detail.docs.includes(n) || editable(n)));
  const others = page.detail.docs.filter((n) => !GROUPED.includes(n)).sort();
  fill(nav, el("ul", {}, shown.map((g) => item(g.key, `#group-${g.key}`, groupLabel(g.key))),
    others.map((n) => item(n, `#${anchor(n)}`, label(n)))));

  if (pendingRef && document.getElementById(`obj-${pendingRef}`)) {
    const id = pendingRef;
    pendingRef = null;
    jump(id);
  } else if (refresh) {
    main.scrollTo({ top, behavior: "instant" }); // the page scrolls smoothly for links, not for a refresh
  } else {
    main.scrollTo({ top: 0, behavior: "instant" });
    if (cur.target) {
      document.getElementById(cur.target)?.scrollIntoView();
    }
  }
}

window.addEventListener("hashchange", () => page && show(false).catch((err) => showError(main, err)));

// Live: refresh when this ticket changes (status, a document saved, Dev's code) or an agent finishes an answer on it.
// Events come in bursts (an answer writes several documents): one reload per burst.
const live = document.getElementById("live");
let timer = null;
let busy = Promise.resolve();
const refresh = () => {
  clearTimeout(timer);
  if (editing) {
    refreshLater = true;
    return;
  }
  timer = setTimeout(() => {
    busy = busy.then(() => load(true)).catch(() => {
      // keep the last good page; the next event or reconnect tries again
    });
  }, 800);
};
const mine = (e) => {
  const data = JSON.parse(e.data);
  return data.taskId === ticketId;
};
const events = new EventSource(`/api/events?project=${encodeURIComponent(projectName)}`);
events.addEventListener("task", (e) => mine(e) && refresh());
events.addEventListener("agent", (e) => mine(e) && JSON.parse(e.data).state === "done" && refresh());
events.addEventListener("error", () => {
  live.textContent = t("reader.offline");
  live.className = "small error";
});
events.addEventListener("open", () => {
  const wasDown = live.classList.contains("error");
  live.textContent = t("reader.live");
  live.className = "small muted";
  if (wasDown) {
    refresh(); // what changed while the stream was down
  }
});

load().catch((err) => showError(main, err));
